//! No recipient reconstruction, authorization, delivery or retention here.
use crate::buffers::{env_table, throw_new};
use crate::jvm_text::{finish, read, with_units, write};
use jni_sys::{jboolean, jclass, jint, jlong, jlongArray, jobjectArray, jstring, JNIEnv, JNI_ABORT, JNI_TRUE};
use mail_backend::compose_recipients::{check, unresolved, RecipientError, RecipientField};
use mail_backend::draft::{forward_subject, reply_subject};

// The only writable projection is the private save-order buffer.
unsafe fn token_geometry(
    env: *mut JNIEnv, words: jlongArray, save: bool, cursor: jint, replacement: jint,
) -> Option<jlong> {
    if words.is_null() { return None; }
    let jni = env_table(env);
    let len = jni.GetArrayLength.unwrap()(env, words) as usize;
    if len == 0 || len > isize::MAX as usize / 8 { return None; }
    let data = jni.GetLongArrayElements.unwrap()(env, words, core::ptr::null_mut());
    if data.is_null() { return None; }
    let result = if save {
        let keys = core::slice::from_raw_parts_mut(data, len);
        mail_backend::compose_recipients::tokens::saved_order(keys).map(i64::from)
    } else {
        let bounds = core::slice::from_raw_parts(data, len);
        Some(mail_backend::compose_recipients::tokens::candidate(bounds, cursor, replacement))
    };
    let mode = if save && result.is_some() { 0 } else { JNI_ABORT };
    jni.ReleaseLongArrayElements.unwrap()(env, words, data, mode);
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ComposerFields_tokenRangeV1(
    env: *mut JNIEnv, _: jclass, bounds: jlongArray, cursor: jint, replacement: jint,
) -> jlong {
    token_geometry(env, bounds, false, cursor, replacement).unwrap_or(i64::MIN)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ComposerFields_tokenOrderV1(
    env: *mut JNIEnv, _: jclass, starts: jlongArray,
) -> jint {
    token_geometry(env, starts, true, 0, 0).unwrap_or(-1) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerFields_retainedField(
    _: *mut JNIEnv, _: jclass, field: jint, cc: jboolean, bcc: jboolean,
) -> jint {
    use RecipientField::{To, Cc, Bcc};
    let focus = match field { 1 => To, 2 => Cc, 3 => Bcc, _ => return 0 };
    focus.after_rows(cc == JNI_TRUE, bcc == JNI_TRUE) as jint + 1
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerFields_promptV1(
    _: *mut JNIEnv, _: jclass, prompt: jint, variant: jboolean,
) -> jint {
    mail_backend::compose_recipients::protection::prompt(prompt, variant == JNI_TRUE)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerFields_buildReceiptV1(
    _: *mut JNIEnv, _: jclass, attached: jboolean, cancelled: jboolean,
    message: jboolean, error: jboolean, prompt: jboolean,
) -> jint {
    mail_backend::composer_write::build_receipt(
        attached == JNI_TRUE, cancelled == JNI_TRUE, message == JNI_TRUE,
        error == JNI_TRUE, prompt == JNI_TRUE,
    ) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerFields_pickedRow(
    _: *mut JNIEnv, _: jclass, current: jboolean, count: jint,
) -> jint {
    match mail_backend::compose_recipients::contacts::picked(current == JNI_TRUE, 0..count) {
        Ok(Some(row)) => row, Ok(None) => -2, Err(_) => -1,
    }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_ComposerFields_protectionV2(
    _: *mut JNIEnv, _: jclass, provider: jint, mode: jint, key: jboolean, inline: jboolean,
    drafts: jboolean, reply: jboolean, prefer: jboolean, mutual: jboolean, available: jboolean,
    confirmed: jboolean, failed: jboolean, pending: jboolean, protect_subject: jboolean,
) -> jint {
    use mail_backend::compose_recipients::protection::{Inputs, Mode, Provider};
    let provider = match provider {
        0 => Provider::Absent, 1 => Provider::Starting, 2 => Provider::Failed, 3 => Provider::Ready, _ => return -1,
    };
    let mode = match mode {
        0 => Mode::Sign, 1 => Mode::Default, 2 => Mode::Disable, 3 => Mode::Enable, _ => return -1,
    };
    Inputs { provider, mode, key: key == JNI_TRUE, inline: inline == JNI_TRUE, protect_drafts: drafts == JNI_TRUE,
        reply: reply == JNI_TRUE, prefer: prefer == JNI_TRUE, mutual: mutual == JNI_TRUE, available: available == JNI_TRUE,
        confirmed: confirmed == JNI_TRUE, failed: failed == JNI_TRUE, pending: pending == JNI_TRUE }
        .with_payloads(protect_subject == JNI_TRUE)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ComposerFields_subject(
    env: *mut JNIEnv, _: jclass, source: jstring, forward: jboolean,
) -> jstring {
    finish(env, (|| {
        if source.is_null() { return write(env, ""); }
        let text = read(env, source)?;
        write(env, if forward == JNI_TRUE { forward_subject(Some(&text)) } else { reply_subject(text) })
    })())
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ComposerFields_bcc(
    env: *mut JNIEnv, _: jclass, rows: jni_sys::jintArray, current: jint, tracked: jint, automatic: jboolean,
) -> jint {
    if rows.is_null() || current < 0 || tracked < 0 { return -1; }
    let jni = env_table(env);
    let n = jni.GetArrayLength.unwrap()(env, rows) as usize;
    if n == 0 || n > isize::MAX as usize / 4 { return -1; }
    let data = jni.GetIntArrayElements.unwrap()(env, rows, core::ptr::null_mut());
    if data.is_null() { return -1; }
    // Private transient projection. No provider, tokens or address text cross JNI.
    let count = mail_backend::compose_recipients::bcc::project(
        core::slice::from_raw_parts_mut(data, n), current as usize, tracked as usize, automatic == JNI_TRUE);
    jni.ReleaseIntArrayElements.unwrap()(env, rows, data, if count.is_some() { 0 } else { jni_sys::JNI_ABORT });
    count.map_or(-1, |n| n as jint)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ComposerFields_recipients(
    env: *mut JNIEnv, _: jclass, sending: jboolean, reply: jboolean, needs: jboolean,
    to: jobjectArray, cc: jobjectArray, any_bcc: jboolean,
    pending_to: jboolean, pending_cc: jboolean, pending_bcc: jboolean,
) -> jint {
    let jni = env_table(env);
    if to.is_null() || cc.is_null() {
        throw_new(env, c"java/lang/NullPointerException", c"Missing recipient fields");
        return -1;
    }
    let groups = [to, cc];
    let lengths = groups.map(|group| jni.GetArrayLength.unwrap()(env, group));
    let present = [lengths[0] != 0, lengths[1] != 0, any_bcc == JNI_TRUE];
    let pending = [pending_to, pending_cc, pending_bcc].map(|value| value == JNI_TRUE);
    let result = check(sending == JNI_TRUE, reply == JNI_TRUE, needs == JNI_TRUE,
        present, pending, |field, complete| {
            let index = field as usize;
            (0..lengths[index]).any(|i| {
                let item = jni.GetObjectArrayElement.unwrap()(env, groups[index], i);
                if item.is_null() {
                    throw_new(env, c"java/lang/NullPointerException", c"Missing recipient");
                    return true;
                }
                let invalid = with_units(env, item, |units| Some(unresolved(units.iter().copied(), complete)));
                jni.DeleteLocalRef.unwrap()(env, item);
                invalid.unwrap_or(true)
            })
        });
    match result {
        Ok(()) => 0,
        Err(RecipientError::Incomplete(RecipientField::To)) => 1,
        Err(RecipientError::Incomplete(RecipientField::Cc)) => 2,
        Err(RecipientError::Incomplete(RecipientField::Bcc)) => 3,
        Err(RecipientError::NoRecipients) => 4,
        Err(_) => -1,
    }
}
