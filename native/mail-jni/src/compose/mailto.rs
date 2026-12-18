//! URI decoding belongs to the same owner as desktop draft launch, never to
//! Android query/form decoding. No query fields leave the link-menu path.
use crate::jvm_text::{fields, finish, read, write};
use jni_sys::{jclass, jobjectArray, jstring, JNIEnv};
use mail_backend::draft::mailto::{first_list_post_mailto, parse, parse_link, path_recipient};
use std::ptr::null_mut;

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_helper_MailTo_decode(
    env: *mut JNIEnv, _: jclass, uri: jstring,
) -> jobjectArray {
    finish(env, (|| {
        let Ok(link) = parse_link(&read(env, uri)?) else { return Some(null_mut()); };
        let draft = &link.fields;
        fields(env, [
            Some(draft.to.as_str()), Some(draft.cc.as_str()), Some(draft.bcc.as_str()),
            draft.in_reply_to.as_ref().map(|reply| reply.message_id()),
            link.has_subject.then_some(draft.subject.as_str()),
            link.has_body.then_some(draft.body.as_str()),
        ])
    })())
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_helper_MailTo_path(
    env: *mut JNIEnv, _: jclass, uri: jstring,
) -> jstring {
    finish(env, (|| {
        let link = read(env, uri)?;
        match path_recipient(&link) {
            Some(recipient) => write(env, recipient),
            None => Some(null_mut()),
        }
    })())
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_helper_MailTo_post(
    env: *mut JNIEnv, _: jclass, header: jstring,
) -> jstring {
    finish(env, (|| {
        match first_list_post_mailto(&read(env, header)?).and_then(|uri| parse(uri).ok()) {
            Some(draft) if !draft.to.is_empty() => write(env, draft.to),
            _ => Some(null_mut()),
        }
    })())
}
