use jni_sys::*;
use smallthingz_native_ui::composer::{form::*, stui_mail_composer_project};

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeComposer_projectNative(
    _: *mut JNIEnv, _: jclass, query: jint, bits: jint,
) -> jint {
    stui_mail_composer_project(query, bits as u32)
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_MailComposerForm_rowsNative(
    env: *mut JNIEnv, _: jclass, header: jboolean,
) -> jintArray {
    let mut words = [0; 15 * 7];
    let n = stui_mail_composer_form_rows(header != 0, words.as_mut_ptr(), words.len());
    let Some(frame) = words.get(..n) else { return std::ptr::null_mut() };
    crate::arrays::ints(env, frame)
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_MailComposerForm_quoteNative(
    _: *mut JNIEnv, _: jclass, mode: jint, html: jboolean,
) -> jint {
    stui_mail_composer_quote_controls(mode, html != 0)
}
