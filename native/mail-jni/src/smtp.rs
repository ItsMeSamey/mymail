//! JVM bridge for the existing enhanced SMTP reply prefix classifier.

use jni_sys::{jbyte, jbyteArray, jint, jobject, JNIEnv, JNI_FALSE};

use crate::buffers::env_table;

extern "C" {
    fn mail_smtp_status_v1(reply_class: i32, prefix: *const u8, count: usize) -> i32;
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_SmtpStatusBackend_parse(
    env: *mut JNIEnv,
    _owner: jobject,
    reply_class: jint,
    input: jbyteArray,
) -> jint {
    unsafe {
        let jni = env_table(env);
        let mut prefix = [0 as jbyte; 10];
        let count = jni.GetArrayLength.unwrap()(env, input);
        if count as usize > prefix.len() {
            return -1;
        }
        jni.GetByteArrayRegion.unwrap()(env, input, 0, count, prefix.as_mut_ptr());
        if jni.ExceptionCheck.unwrap()(env) != JNI_FALSE {
            return -1;
        }
        mail_smtp_status_v1(reply_class, prefix.as_ptr().cast(), count as usize)
    }
}
