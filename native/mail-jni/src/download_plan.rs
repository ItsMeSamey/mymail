use core::ptr::null_mut;
use jni_sys::{jboolean, jbyteArray, jint, jlong, jlongArray, jobject, JNIEnv, JNI_FALSE, JNI_TRUE};
use mail_backend::download_plan;

use crate::buffers::{env_table, throw_new};

extern "C" {
    fn mail_download_actions_v1(pop3: bool, rows: *mut u8, count: usize);
    fn mail_download_order_imap_v1(rows: *mut u64, count: usize);
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_backend_api_FolderDownloadPlan_epochV1(
    _env: *mut JNIEnv, _owner: jobject, known: jboolean, previous: jlong, current: jlong, count: jint,
) -> jint {
    download_plan::checkpoint::epoch((known == JNI_TRUE).then_some(previous), current, count) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_backend_api_FolderDownloadPlan_advancePopV1(
    _env: *mut JNIEnv, _owner: jobject, previous: jlong, oldest: jlong, started: jlong,
) -> jboolean {
    download_plan::checkpoint::advance_pop(previous, oldest, started) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_backend_api_FolderDownloadPlan_pollActionsV1(
    env: *mut JNIEnv, _owner: jobject,
) -> jbyteArray {
    unsafe { byte_table(env, &download_plan::poll_actions()) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_backend_api_FolderDownloadPlan_flagPageV2(
    env: *mut JNIEnv, _owner: jobject, rows: jlongArray, generation: jlong, mask: jint, delete: jboolean,
) -> jint {
    unsafe {
        let jni = env_table(env);
        if rows.is_null() { return -1; }
        let n = jni.GetArrayLength.unwrap()(env, rows);
        if !(1..=128).contains(&n) { return -1; }
        let data = jni.GetPrimitiveArrayCritical.unwrap()(env, rows, null_mut());
        if data.is_null() { return -1; }
        let slots = core::slice::from_raw_parts_mut(data.cast::<i64>(), n as usize);
        let result = download_plan::flag_page(slots, generation, mask, delete == JNI_TRUE);
        jni.ReleasePrimitiveArrayCritical.unwrap()(env, rows, data, 0);
        result.map_or(-1, i32::from)
    }
}

unsafe fn byte_table(env: *mut JNIEnv, policy: &[u8]) -> jbyteArray {
    unsafe {
        let jni = env_table(env);
        let n = policy.len() as jint;
        let result = jni.NewByteArray.unwrap()(env, n);
        if !result.is_null() {
            jni.SetByteArrayRegion.unwrap()(env, result, 0, n, policy.as_ptr().cast());
        }
        result
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_backend_api_FolderDownloadPlan_actions(
    env: *mut JNIEnv,
    _owner: jobject,
    pop3: jboolean,
    rows: jbyteArray,
) {
    unsafe {
        let jni = env_table(env);
        let n = jni.GetArrayLength.unwrap()(env, rows);
        let mut chunk = [0i8; 512];
        let mut offset = 0;
        while offset < n {
            let count = (n - offset).min(chunk.len() as i32);
            jni.GetByteArrayRegion.unwrap()(env, rows, offset, count, chunk.as_mut_ptr());
            if jni.ExceptionCheck.unwrap()(env) != JNI_FALSE {
                return;
            }
            mail_download_actions_v1(pop3 == JNI_TRUE, chunk.as_mut_ptr().cast(), count as usize);
            jni.SetByteArrayRegion.unwrap()(env, rows, offset, count, chunk.as_ptr());
            if jni.ExceptionCheck.unwrap()(env) != JNI_FALSE {
                return;
            }
            offset += count;
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_backend_api_FolderDownloadPlan_windowV1(
    _env: *mut JNIEnv, _owner: jobject, count: jint, configured: jint, default_limit: jint,
) -> jint {
    download_plan::poll_start(count, configured, default_limit).unwrap_or(0)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_backend_api_FolderDownloadPlan_pageV1(
    _env: *mut JNIEnv, _owner: jobject, start: jint, unknown: jboolean, removed: jboolean,
) -> jint {
    download_plan::after_headers(start, unknown == JNI_TRUE, removed == JNI_TRUE) as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_backend_api_FolderDownloadPlan_imapOrderV3(
    env: *mut JNIEnv,
    _owner: jobject,
    rows: jlongArray,
    kind: jint, count: jint,
) {
    unsafe {
        let jni = env_table(env);
        let n = jni.GetArrayLength.unwrap()(env, rows);
        if count < 0 || count > n || !(0..=2).contains(&kind) || (kind == 1 && count % 2 != 0) {
            throw_new(env, c"java/lang/IllegalArgumentException", c"Incomplete IMAP order rows");
            return;
        }
        if count == 0 { return; }
        let data = jni.GetLongArrayElements.unwrap()(env, rows, null_mut());
        if data.is_null() {
            throw_new(env, c"java/lang/OutOfMemoryError", c"Cannot access IMAP download order");
            return;
        }
        // Never hold a JNI critical section over a potentially large sort.
        match kind {
            1 => download_plan::order_compat(core::slice::from_raw_parts_mut(data.cast(), count as usize / 2)),
            2 => download_plan::order_search(core::slice::from_raw_parts_mut(data, count as usize)),
            _ => mail_download_order_imap_v1(data.cast(), count as usize),
        }
        jni.ReleaseLongArrayElements.unwrap()(env, rows, data, 0);
    }
}
