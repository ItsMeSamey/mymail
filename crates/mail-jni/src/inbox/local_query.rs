//! The expression tape carries operator and column metadata only. Actual
//! search values stay in their original UTF-16 strings on the host.
use crate::buffers::{env_table, exception_pending};
use jni_sys::{jbyteArray, jint, jobject, jstring, JNIEnv};
use std::ptr::null_mut;

unsafe fn text(env: *mut JNIEnv, input: jstring) -> Option<String> {
    if input.is_null() { return None; }
    unsafe {
        let jni = env_table(env);
        let len = jni.GetStringLength.unwrap()(env, input) as usize;
        if len == 0 { return Some(String::new()); }
        if len > isize::MAX as usize / 2 { return None; }
        let raw = jni.GetStringChars.unwrap()(env, input, null_mut());
        if raw.is_null() { return None; }
        let value = String::from_utf16(std::slice::from_raw_parts(raw, len)).ok();
        jni.ReleaseStringChars.unwrap()(env, input, raw);
        value
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_search_sql_LocalQuery_queryV2(
    env: *mut JNIEnv, _owner: jobject, kind: jint, input: jstring, extra: jstring, patterns: jbyteArray,
) -> jstring {
    unsafe {
        let Some(input) = text(env, input) else { return null_mut() };
        let Some(extra) = text(env, extra) else { return null_mut() };
        let Some(plan) = mail_backend::local_query::plan(kind, &input, &extra) else { return null_mut() };
        let jni = env_table(env);
        if !patterns.is_null() {
            let len = jni.GetArrayLength.unwrap()(env, patterns);
            if len as usize != plan.contains.len() { return null_mut(); }
            if len > 0 {
                jni.SetByteArrayRegion.unwrap()(env, patterns, 0, len, plan.contains.as_ptr().cast());
                if exception_pending(env) { return null_mut(); }
            }
        } else if !plan.contains.is_empty() {
            return null_mut();
        }
        let units: Vec<u16> = plan.sql.encode_utf16().collect();
        let Ok(len) = jint::try_from(units.len()) else { return null_mut() };
        jni.NewString.unwrap()(env, units.as_ptr(), len)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_search_sql_LocalQuery_restoreBodyPlanV1(
    env: *mut JNIEnv, _: jobject,
) -> jbyteArray {
    use mail_backend::local_query::BODY_RESTORE_PLAN;
    unsafe {
        let jni = env_table(env);
        let len = BODY_RESTORE_PLAN.len() as jint;
        let result = jni.NewByteArray.unwrap()(env, len);
        if !result.is_null() {
            jni.SetByteArrayRegion.unwrap()(env, result, 0, len, BODY_RESTORE_PLAN.as_ptr().cast());
        }
        result
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_search_sql_LocalQuery_localLoadPlanV1(
    env: *mut JNIEnv, _: jobject,
) -> jbyteArray {
    use mail_backend::local_query::LOCAL_LOAD_PLAN;
    unsafe {
        let jni = env_table(env);
        let len = LOCAL_LOAD_PLAN.len() as jint;
        let result = jni.NewByteArray.unwrap()(env, len);
        if !result.is_null() {
            jni.SetByteArrayRegion.unwrap()(env, result, 0, len, LOCAL_LOAD_PLAN.as_ptr().cast());
        }
        result
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_search_sql_LocalQuery_copyPartsV2(
    env: *mut JNIEnv, _: jobject, root: jni_sys::jlong, first: jni_sys::jlong, metadata: jni_sys::jlongArray,
) -> jni_sys::jboolean {
    if metadata.is_null() { return 0; }
    let jni = unsafe { env_table(env) };
    let words = unsafe { jni.GetArrayLength.unwrap()(env, metadata) } as usize;
    if words == 0 || words % 3 != 0 || words > isize::MAX as usize / 8 { return 0; }
    let ptr = unsafe { jni.GetLongArrayElements.unwrap()(env, metadata, null_mut()) };
    if ptr.is_null() { return 0; }
    // The host owns this call-scoped array; even if the VM pins instead of
    // copying, no output is consumed unless the entire tree was validated.
    let rows = unsafe { std::slice::from_raw_parts_mut(ptr.cast::<[i64; 3]>(), words / 3) };
    let valid = mail_backend::local_query::plan_copy_parts(root, first, rows).is_some();
    let mode = if valid { 0 } else { jni_sys::JNI_ABORT };
    unsafe { jni.ReleaseLongArrayElements.unwrap()(env, metadata, ptr, mode) };
    u8::from(valid)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_search_sql_LocalQuery_flagsV1(
    env: *mut JNIEnv, _: jobject, text: jstring, columns: jint, mode: jint,
) -> jint {
    use mail_backend::local_query::stored_flags;
    if text.is_null() { return stored_flags(&[], columns, mode).unwrap_or(-1); }
    let jni = unsafe { env_table(env) };
    let len = unsafe { jni.GetStringLength.unwrap()(env, text) } as usize;
    if len > isize::MAX as usize / 2 { return -1; }
    let data = unsafe { jni.GetStringChars.unwrap()(env, text, null_mut()) };
    if data.is_null() { return -1; }
    let mask = stored_flags(unsafe { core::slice::from_raw_parts(data, len) }, columns, mode);
    unsafe { jni.ReleaseStringChars.unwrap()(env, text, data) };
    mask.unwrap_or(-1)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_search_sql_LocalQuery_changeFlagsV1(
    env: *mut JNIEnv, _: jobject, value: jstring, name: jstring, set: jni_sys::jboolean,
) -> jstring {
    unsafe {
        let Some(value) = text(env, value) else { return null_mut() };
        let Some(name) = text(env, name) else { return null_mut() };
        let Some(output) = mail_backend::local_query::change_flags(&value, &name, set != 0) else {
            return null_mut();
        };
        let Ok(output) = std::ffi::CString::new(output) else { return null_mut() };
        env_table(env).NewStringUTF.unwrap()(env, output.as_ptr())
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_search_sql_LocalQuery_labelV1(
    env: *mut JNIEnv, _: jobject, name: jstring,
) -> jstring {
    unsafe { compact(env, name, |raw, output| output.extend(mail_backend::folder_roles::refresh::label_units(raw))) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_search_sql_LocalQuery_clearDownloadV1(
    env: *mut JNIEnv, _: jobject, input: jstring,
) -> jstring {
    unsafe { compact(env, input, mail_backend::local_query::strip_download) }
}

// Both transformations remove units only. Equal length means the input is unchanged.
unsafe fn compact(env: *mut JNIEnv, name: jstring, edit: impl FnOnce(&[u16], &mut Vec<u16>)) -> jstring {
    if name.is_null() { return null_mut(); }
    unsafe {
        let jni = env_table(env);
        let len = jni.GetStringLength.unwrap()(env, name) as usize;
        let mut output = Vec::new();
        if output.try_reserve_exact(len).is_err() { return null_mut(); }
        let input = jni.GetStringChars.unwrap()(env, name, null_mut());
        if input.is_null() { return null_mut(); }
        let raw = core::slice::from_raw_parts(input, len);
        edit(raw, &mut output);
        jni.ReleaseStringChars.unwrap()(env, name, input);
        if output.len() == len { name } else { jni.NewString.unwrap()(env, output.as_ptr(), output.len() as jint) }
    }
}
