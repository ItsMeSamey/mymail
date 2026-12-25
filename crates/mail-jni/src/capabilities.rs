use core::{ffi::CStr, ptr::null_mut};
use jni_sys::{jstring, JNIEnv};
use mail_backend::capabilities;
use crate::buffers::env_table;

/// JNI modified UTF-8 agrees with the wire on ASCII. Encoded NUL and
/// non-ASCII bytes cannot be accepted as keyword or parameter characters.
unsafe fn inspect<T>(env: *mut JNIEnv, line: jstring, f: impl FnOnce(&[u8]) -> T) -> Option<T> {
    if line.is_null() { return None; }
    unsafe {
        let jni = env_table(env);
        let p = jni.GetStringUTFChars.unwrap()(env, line, null_mut());
        if p.is_null() { return None; }
        let value = f(CStr::from_ptr(p).to_bytes());
        jni.ReleaseStringUTFChars.unwrap()(env, line, p);
        Some(value)
    }
}

#[cfg(feature = "download-plan")]
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_store_pop3_Pop3Capabilities_capaV1(
    env: *mut JNIEnv, _owner: jni_sys::jclass, line: jstring,
) -> i32 {
    unsafe { inspect(env, line, capabilities::capa).unwrap_or(0) as i32 }
}

#[cfg(feature = "smtp-status")]
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_SmtpStatusBackend_ehloV1(
    env: *mut JNIEnv, _owner: jni_sys::jobject, line: jstring,
) -> jni_sys::jintArray {
    unsafe {
        let Some(Some(ends)) = inspect(env, line, capabilities::ehlo) else { return null_mut() };
        let jni = env_table(env);
        let n = ends.len() as i32;
        let out = jni.NewIntArray.unwrap()(env, n);
        if !out.is_null() {
            jni.SetIntArrayRegion.unwrap()(env, out, 0, n, ends.as_ptr());
        }
        out
    }
}
