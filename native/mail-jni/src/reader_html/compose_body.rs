//! Draft and outgoing body projection only. No transport, persistence or
//! access to account state. Null quote/signature means intentionally absent.
use super::{env_table, finish, html_conversion, throw_new, with_units};
use jni_sys::{jboolean, jclass, jint, jintArray, jlong, jsize, jstring, JNIEnv, JNI_TRUE};
use mail_backend::compose_body::{assemble_html, build_plain, BodyOptions};
use std::borrow::Cow;

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_message_TextBodyBuilder_mimeProgramV1(
    _: *mut JNIEnv, _: jclass, html: jboolean, attachments: jboolean, inline: jboolean,
    draft: jboolean, shown: jboolean, signature: jboolean, plain: jboolean, rich: jboolean,
) -> jlong {
    use mail_backend::compose_body::{BodyPlan, MimeTree};
    let tree = MimeTree::new(html != 0, attachments != 0, inline != 0);
    let body = BodyPlan::new(draft != 0, shown != 0, signature != 0, plain != 0, rich != 0);
    tree.android_program(body, draft != 0) as jlong
}

fn convert(input: &[u16], from_html: bool, to_html: bool) -> Cow<'_, [u16]> {
    if from_html == to_html { return Cow::Borrowed(input); }
    let source = String::from_utf16_lossy(input);
    let result = if to_html {
        html_conversion::text_to_html_fragment(&source)
    } else {
        html_conversion::html_to_text(&source)
    };
    Cow::Owned(result.encode_utf16().collect())
}

unsafe fn optional<T>(
    env: *mut JNIEnv, value: jstring, action: impl FnOnce(&[u16]) -> Option<T>,
) -> Option<T> {
    if value.is_null() { action(&[]) } else { with_units(env, value, action) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_TextBodyBuilder_assemble(
    env: *mut JNIEnv, _: jclass, text: jstring, signature: jstring, quote: jstring,
    header: jint, footer: jint, html: jboolean, signature_html: jboolean,
    reply_after: jboolean, signature_before: jboolean, separator: jboolean, span: jintArray,
) -> jstring {
    let jni = env_table(env);
    if span.is_null() || jni.GetArrayLength.unwrap()(env, span) != 2 {
        throw_new(env, c"java/lang/IllegalArgumentException", c"Missing draft span");
        return std::ptr::null_mut();
    }
    let options = BodyOptions {
        include_quote: !quote.is_null(), reply_after_quote: reply_after == JNI_TRUE,
        signature_before_quote: signature_before == JNI_TRUE, append_signature: !signature.is_null(),
        original_signature_present: !signature.is_null(), insert_separator: separator == JNI_TRUE,
    };
    let html = html == JNI_TRUE;
    let body = with_units(env, text, |content| {
        let content = convert(content, false, html);
        optional(env, signature, |raw| {
            // A rich signature headed for HTML passed the injected sanitizer
            // before this call. Plain projection receives its original markup.
            let signature = if options.append_signature {
                convert(raw, signature_html == JNI_TRUE, html)
            } else { Cow::Borrowed(raw) };
            optional(env, quote, |quoted| {
                let size = content.len().checked_add(signature.len())?
                    .checked_add(quoted.len())?.checked_add(48)?;
                if size > isize::MAX as usize / 2 { return None; }
                Some(if html {
                    assemble_html(&content, &signature, quoted, header as usize, footer as usize, options)
                } else {
                    build_plain(&content, &signature, quoted, options)
                })
            })
        })
    });
    finish(env, body.and_then(|body| {
        let count = jsize::try_from(body.text.len()).ok()?;
        let result = jni.NewString.unwrap()(env, body.text.as_ptr(), count);
        if result.is_null() { return None; }
        let bounds = [body.composed_offset as jint, body.composed_length as jint];
        jni.SetIntArrayRegion.unwrap()(env, span, 0, 2, bounds.as_ptr());
        Some(result)
    }))
}
