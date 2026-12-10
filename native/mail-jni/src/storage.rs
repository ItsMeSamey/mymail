//! JVM array adapter for the portable storage-accounting operations.

use core::ptr::null_mut;

use jni_sys::{
    jboolean, jint, jlong, jlongArray, jobject, jsize, JNIEnv, JNI_ABORT, JNI_FALSE, JNI_TRUE,
};
use mail_backend::storage::{
    mail_storage_accumulate_parts_v1, mail_storage_add_file_sizes_v1, mail_storage_reconcile_v1,
    mail_storage_sum_volumes_v1,
};

use crate::buffers::{env_table, exception_pending};

const BATCH_SIZE: usize = 128;

unsafe fn make_result(env: *mut JNIEnv, fields: &[jlong]) -> jlongArray {
    unsafe {
        let jni = env_table(env);
        let length = fields.len() as jsize;
        let result = jni.NewLongArray.unwrap()(env, length);
        if !result.is_null() {
            jni.SetLongArrayRegion.unwrap()(env, result, 0, length, fields.as_ptr());
        }
        result
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_StorageBackend_reconcile(
    env: *mut JNIEnv,
    _owner: jobject,
    mode: jint,
    request: jlongArray,
) -> jlongArray {
    unsafe {
        let jni = env_table(env);
        let mut fields = [0; 15];
        let mut result = [0; 18];
        let length = fields.len() as jsize;
        if request.is_null() || jni.GetArrayLength.unwrap()(env, request) != length {
            return null_mut();
        }
        jni.GetLongArrayRegion.unwrap()(env, request, 0, length, fields.as_mut_ptr());
        if exception_pending(env) || mail_storage_reconcile_v1(mode, &fields, &mut result) == 0 {
            return null_mut();
        }
        make_result(env, &result)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_StorageBackend_sumVolumes(
    env: *mut JNIEnv,
    _owner: jobject,
    request: jlongArray,
) -> jlongArray {
    if request.is_null() {
        return null_mut();
    }
    unsafe {
        let jni = env_table(env);
        let count = jni.GetArrayLength.unwrap()(env, request);
        if count % 3 != 0 {
            return null_mut();
        }
        let mut result = [0; 3];
        let ok = if count == 0 {
            mail_storage_sum_volumes_v1(core::ptr::null(), 0, &mut result)
        } else {
            let fields = jni.GetLongArrayElements.unwrap()(env, request, null_mut());
            if fields.is_null() {
                return null_mut();
            }
            let ok = mail_storage_sum_volumes_v1(fields, count as usize, &mut result);
            jni.ReleaseLongArrayElements.unwrap()(env, request, fields, JNI_ABORT);
            ok
        };
        if ok == 0 {
            return null_mut();
        }
        make_result(env, &result)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_StorageBackend_addFileSizes(
    env: *mut JNIEnv,
    _owner: jobject,
    previous: jlong,
    blocks: jboolean,
    request: jlongArray,
    count: jint,
) -> jlong {
    if request.is_null() || !(0..=BATCH_SIZE as jint).contains(&count) {
        return -1;
    }
    unsafe {
        let jni = env_table(env);
        if count > jni.GetArrayLength.unwrap()(env, request) {
            return -1;
        }
        let mut fields = [0; BATCH_SIZE];
        jni.GetLongArrayRegion.unwrap()(env, request, 0, count, fields.as_mut_ptr());
        if exception_pending(env) {
            return -1;
        }
        mail_storage_add_file_sizes_v1(
            previous,
            i32::from(blocks == JNI_TRUE),
            fields.as_ptr(),
            count as usize,
        )
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_StorageBackend_accumulateParts(
    env: *mut JNIEnv,
    _owner: jobject,
    state: jlongArray,
    request: jlongArray,
    count: jint,
) -> jboolean {
    if state.is_null() || request.is_null() || !(0..=BATCH_SIZE as jint).contains(&count) {
        return JNI_FALSE;
    }
    unsafe {
        let jni = env_table(env);
        let mut totals = [0; 6];
        let mut rows = [[0; 2]; BATCH_SIZE];
        let state_length = totals.len() as jsize;
        let input_length = 2 * count;
        let length = jni.GetArrayLength.unwrap();
        if length(env, state) != state_length || length(env, request) < input_length {
            return JNI_FALSE;
        }

        let read = jni.GetLongArrayRegion.unwrap();
        read(env, state, 0, state_length, totals.as_mut_ptr());
        if exception_pending(env) {
            return JNI_FALSE;
        }
        read(env, request, 0, input_length, rows.as_mut_ptr().cast());
        if exception_pending(env)
            || mail_storage_accumulate_parts_v1(&mut totals, rows.as_ptr(), count as usize) == 0
        {
            return JNI_FALSE;
        }
        jni.SetLongArrayRegion.unwrap()(env, state, 0, state_length, totals.as_ptr());
        JNI_TRUE
    }
}
