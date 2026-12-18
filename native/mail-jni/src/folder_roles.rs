use core::ptr::null_mut;
use jni_sys::{jcharArray, jint, jintArray, jobject, jsize, jstring, JNIEnv, JNI_ABORT};

use crate::buffers::env_table;

extern "C" {
    fn mail_folder_roles_v1(input: *const u16, len: usize, output: *mut i32, count: usize)
        -> i32;
}

unsafe fn fill_result(
    env: *mut JNIEnv,
    input: *const u16,
    input_count: jsize,
    result: jintArray,
) -> jint {
    unsafe {
        let jni = env_table(env);
        let count = jni.GetArrayLength.unwrap()(env, result);
        let output = if count == 0 {
            null_mut()
        } else {
            jni.GetIntArrayElements.unwrap()(env, result, null_mut())
        };
        if count != 0 && output.is_null() {
            return 2;
        }

        let status = mail_folder_roles_v1(input, input_count as usize, output, count as usize);
        if !output.is_null() {
            let mode = if status == 0 { 0 } else { JNI_ABORT };
            jni.ReleaseIntArrayElements.unwrap()(env, result, output, mode);
        }
        status
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_FolderRoleBackend_planV1(
    env: *mut JNIEnv,
    _owner: jobject,
    packet: jstring,
    result: jintArray,
) -> jint {
    if packet.is_null() || result.is_null() {
        return 1;
    }

    unsafe {
        let jni = env_table(env);
        let input_count = jni.GetStringLength.unwrap()(env, packet);
        let input = jni.GetStringChars.unwrap()(env, packet, null_mut());
        if input.is_null() {
            return 2;
        }
        let status = fill_result(env, input, input_count, result);
        jni.ReleaseStringChars.unwrap()(env, packet, input);
        status
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_FolderRoleBackend_discoverV2(
    env: *mut JNIEnv,
    _owner: jobject,
    packet: jcharArray,
    result: jintArray,
) -> jint {
    if packet.is_null() || result.is_null() {
        return 1;
    }

    unsafe {
        let jni = env_table(env);
        let input_count = jni.GetArrayLength.unwrap()(env, packet);
        let input = jni.GetCharArrayElements.unwrap()(env, packet, null_mut());
        if input.is_null() {
            return 2;
        }
        let status = fill_result(env, input, input_count, result);
        jni.ReleaseCharArrayElements.unwrap()(env, packet, input, JNI_ABORT);
        status
    }
}
