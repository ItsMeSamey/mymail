use core::ptr::null_mut;
use jni_sys::{jboolean, jbyteArray, jlongArray, jobject, JNIEnv, JNI_FALSE, JNI_TRUE};

use crate::buffers::env_table;

extern "C" {
    fn mail_download_actions_v1(pop3: bool, rows: *mut u8, count: usize);
    fn mail_download_order_imap_v1(rows: *mut u64, count: usize);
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
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_backend_api_FolderDownloadPlan_imapOrder(
    env: *mut JNIEnv,
    _owner: jobject,
    rows: jlongArray,
) {
    unsafe {
        let jni = env_table(env);
        let n = jni.GetArrayLength.unwrap()(env, rows);
        if n == 0 {
            return;
        }
        let data = jni.GetLongArrayElements.unwrap()(env, rows, null_mut());
        if data.is_null() {
            if jni.ExceptionCheck.unwrap()(env) == JNI_FALSE {
                let class = jni.FindClass.unwrap()(env, c"java/lang/OutOfMemoryError".as_ptr());
                if !class.is_null() {
                    jni.ThrowNew.unwrap()(env, class, c"Cannot access IMAP download order".as_ptr());
                }
            }
            return;
        }
        mail_download_order_imap_v1(data.cast(), n as usize);
        jni.ReleaseLongArrayElements.unwrap()(env, rows, data, 0);
    }
}
