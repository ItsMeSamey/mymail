//! One synchronous snapshot of the active picker. No platform references
//! survive the call; the platform still validates ownership and SAF grants.
use jni_sys::{jbyteArray, jint, jobject, jobjectArray, JNIEnv, JNI_ABORT};
use mail_backend::attachment::reader::{directory_selection, picker_part};
use std::ptr::null_mut;

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_mail_message_reader_ui_NativeMessageCapability_pickerPart(
    env: *mut JNIEnv, _: jobject, facts: jbyteArray,
) -> jint {
    if facts.is_null() { return -1; }
    let j = crate::buffers::env_table(env);
    let count = j.GetArrayLength.unwrap()(env, facts);
    if count <= 0 { return -1; }
    let ptr = j.GetByteArrayElements.unwrap()(env, facts, null_mut());
    if ptr.is_null() { return -1; }
    let rows = std::slice::from_raw_parts(ptr, count as usize);
    let index = picker_part(rows.iter().enumerate().filter_map(|(i, &fact)| match fact {
        1 => Some((i as jint, false)),
        2 => Some((i as jint, true)),
        _ => None,
    }));
    j.ReleaseByteArrayElements.unwrap()(env, facts, ptr, JNI_ABORT);
    index.unwrap_or(-1)
}

unsafe fn canonical(env: *mut JNIEnv, fields: jobjectArray) -> Option<Vec<u8>> {
    if fields.is_null() { return None; }
    let j = crate::buffers::env_table(env);
    let count = j.GetArrayLength.unwrap()(env, fields);
    if count <= 0 || count % 3 != 0 { return None; }
    let text = |i| -> Option<Option<String>> {
        let value = j.GetObjectArrayElement.unwrap()(env, fields, i);
        if crate::buffers::exception_pending(env) { return None; }
        if value.is_null() { return Some(None); }
        // Reject malformed identities rather than collapsing two distinct
        // source keys to a single lossy replacement character.
        let decoded = crate::jvm_text::with_units(env, value, |units| String::from_utf16(units).ok());
        j.DeleteLocalRef.unwrap()(env, value);
        decoded.map(Some)
    };
    let mut rows = Vec::new();
    rows.try_reserve_exact(count as usize / 3).ok()?;
    for i in (0..count).step_by(3) {
        rows.push((text(i)??, text(i + 1)?, text(i + 2)?));
    }
    directory_selection(&mut rows)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_mail_message_reader_ui_NativeMessageCapability_checkpoint(
    env: *mut JNIEnv, _: jobject, fields: jobjectArray,
) -> jbyteArray {
    let Some(bytes) = canonical(env, fields) else { return null_mut() };
    let Ok(len) = jint::try_from(bytes.len()) else { return null_mut() };
    let j = crate::buffers::env_table(env);
    let result = j.NewByteArray.unwrap()(env, len);
    if !result.is_null() {
        j.SetByteArrayRegion.unwrap()(env, result, 0, len, bytes.as_ptr().cast());
    }
    result
}
