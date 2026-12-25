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

use mail_backend::storage::schema;

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_StorageBackend_schemaStatementV1(
    env: *mut JNIEnv, _: jobject, code: jint,
) -> jni_sys::jstring {
    let sql = match code {
        0 => schema::NONEMPTY,
        1 => schema::INDEX,
        _ => return null_mut(),
    };
    unsafe { env_table(env).NewStringUTF.unwrap()(env, sql.as_ptr()) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_StorageBackend_openSchemaV1(
    env: *mut JNIEnv, _: jobject, version: jint, create: jboolean, executor: jobject,
) -> jint {
    unsafe {
        let jni = env_table(env);
        let class = jni.FindClass.unwrap()(env, c"java/util/function/Predicate".as_ptr());
        if class.is_null() || executor.is_null() || jni.IsInstanceOf.unwrap()(env, executor, class) == 0 {
            return -3;
        }
        let test = jni.GetMethodID.unwrap()(env, class, c"test".as_ptr(), c"(Ljava/lang/Object;)Z".as_ptr());
        if test.is_null() { return -3; }
        schema::install(version, create == JNI_TRUE, |sql| {
            let text = jni.NewStringUTF.unwrap()(env, sql.as_ptr());
            if text.is_null() { return None; }
            let arg = jni_sys::jvalue { l: text };
            let value = jni.CallBooleanMethodA.unwrap()(env, executor, test, &arg);
            jni.DeleteLocalRef.unwrap()(env, text);
            (!exception_pending(env)).then_some(value == JNI_TRUE)
        }).map_or(-3, |result| result as jint)
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_StorageBackend_retirementPlanV1(
    env: *mut JNIEnv, _: jobject,
) -> jni_sys::jbyteArray {
    use mail_backend::storage::retirement::PROGRAM;
    unsafe {
        let jni = env_table(env);
        let size = PROGRAM.len() as jsize;
        let result = jni.NewByteArray.unwrap()(env, size);
        if !result.is_null() {
            jni.SetByteArrayRegion.unwrap()(env, result, 0, size, PROGRAM.as_ptr().cast());
        }
        result
    }
}

const BATCH_SIZE: usize = 128;

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_StorageBackend_quotaOldestV1(
    env: *mut JNIEnv, _: jobject, rows: jlongArray, count: jint, indices: jni_sys::jintArray,
) -> jint {
    use mail_backend::storage::quota::{oldest, KEEP_MAX, MAX, STRIDE};
    if rows.is_null() || indices.is_null() || !(0..=MAX as jint).contains(&count) { return -1; }
    unsafe {
        let j = env_table(env);
        let words = count as usize * STRIDE;
        let limit = j.GetArrayLength.unwrap()(env, indices) as usize;
        if !(1..=KEEP_MAX).contains(&limit) || (j.GetArrayLength.unwrap()(env, rows) as usize) < words {
            return -1;
        }
        let mut input = [0; MAX * STRIDE];
        let mut output = [0; KEEP_MAX];
        j.GetLongArrayRegion.unwrap()(env, rows, 0, words as jint, input.as_mut_ptr());
        if exception_pending(env) { return -1; }
        let Some(keep) = oldest(&input[..words], &mut output[..limit]) else { return -1; };
        j.SetIntArrayRegion.unwrap()(env, indices, 0, keep as jint, output.as_ptr());
        if exception_pending(env) { -1 } else { keep as jint }
    }
}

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

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_preferences_LegacyMailStoragePersister_preferenceFormatV1(
    env: *mut JNIEnv, _: jni_sys::jclass,
) -> jni_sys::jobjectArray {
    use mail_backend::storage::preferences::FORMAT;
    unsafe {
        let jni = env_table(env);
        let string = jni.FindClass.unwrap()(env, c"java/lang/String".as_ptr());
        if string.is_null() { return null_mut(); }
        let out = jni.NewObjectArray.unwrap()(env, FORMAT.len() as jint, string, null_mut());
        if out.is_null() { return null_mut(); }
        for (i, word) in FORMAT.iter().enumerate() {
            let text = jni.NewStringUTF.unwrap()(env, word.as_ptr());
            if text.is_null() { return null_mut(); }
            jni.SetObjectArrayElement.unwrap()(env, out, i as jint, text);
            jni.DeleteLocalRef.unwrap()(env, text);
            if exception_pending(env) { return null_mut(); }
        }
        out
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_preferences_LegacyMailStoragePersister_preferenceEditsV1(
    env: *mut JNIEnv, _: jni_sys::jclass, executor: jobject,
) -> jboolean {
    use jni_sys::jvalue;
    use mail_backend::storage::preferences;
    if executor.is_null() { return JNI_FALSE; }
    unsafe {
        let jni = env_table(env);
        let class = jni.FindClass.unwrap()(env, c"java/util/function/IntUnaryOperator".as_ptr());
        if class.is_null() { return JNI_FALSE; }
        let method = jni.GetMethodID.unwrap()(env, class, c"applyAsInt".as_ptr(), c"(I)I".as_ptr());
        if method.is_null() { return JNI_FALSE; }
        preferences::edit(|effect| {
            let result = jni.CallIntMethodA.unwrap()(env, executor, method, &jvalue { i: effect as jint });
            (!exception_pending(env)).then_some(result)
        }).is_some() as jboolean
    }
}
