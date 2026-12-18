use core::ptr::null_mut;
use jni_sys::{jboolean, jint, jlong, jlongArray, jobject, JNIEnv, JNI_ABORT, JNI_TRUE};
use mail_backend::inbox_session::{pending, refiling};

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxRefiling_confirmationsV1(
    env: *mut JNIEnv, _: jobject,
) -> jni_sys::jbyteArray {
    unsafe {
        let jni = crate::buffers::env_table(env);
        let n = pending::CONFIRMATIONS.len() as jint;
        let out = jni.NewByteArray.unwrap()(env, n);
        if !out.is_null() {
            jni.SetByteArrayRegion.unwrap()(env, out, 0, n, pending::CONFIRMATIONS.as_ptr().cast());
        }
        out
    }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxRefiling_completionV2(
    _: *mut JNIEnv, _: jobject, expected: jint, reply: jint, matches: jboolean, channel: jint,
    destination: jlong, rows: jint, delete_proof: jboolean,
) -> jint {
    pending::action_completion(expected, reply, matches == JNI_TRUE, channel, destination, rows, delete_proof == JNI_TRUE) as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_messagelist_InboxRefiling_partitionV1(
    env: *mut JNIEnv, _: jobject, input: jlongArray, destination: jlong,
    operation: jint, grouped: jboolean,
) -> jlong {
    let Some(dispatch) = refiling::Dispatch::of(operation, grouped == JNI_TRUE) else { return -1 };
    if input.is_null() { return -1; }
    unsafe {
        let j = crate::buffers::env_table(env);
        let count = j.GetArrayLength.unwrap()(env, input) as usize;
        if count == 0 { return 0; }
        if count > isize::MAX as usize / 8 { return -1; }
        // Sorting can allocate; never pin a JNI critical section over it.
        let data = j.GetLongArrayElements.unwrap()(env, input, null_mut());
        if data.is_null() { return -1; }
        let rows = core::slice::from_raw_parts_mut(data.cast::<i64>(), count);
        let result = refiling::partition(rows, destination);
        j.ReleaseLongArrayElements.unwrap()(env, input, data, if result.is_some() { 0 } else { JNI_ABORT });
        result.map_or(-1, |n| ((dispatch as i64) << 32) | n as i64)
    }
}
