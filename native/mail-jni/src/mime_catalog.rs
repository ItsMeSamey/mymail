use core::{ffi::c_char, ptr::null_mut};

use jni_sys::{jboolean, jobject, jstring, JNIEnv, JNI_TRUE};

use crate::buffers::env_table;

extern "C" {
    fn mail_mime_catalog_v1(key: *const c_char, reverse: bool) -> *const c_char;
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_MimeCatalogBackend_lookup(
    env: *mut JNIEnv,
    _owner: jobject,
    key: jstring,
    reverse: jboolean,
) -> jstring {
    unsafe {
        let jni = env_table(env);
        let bytes = jni.GetStringUTFChars.unwrap()(env, key, null_mut());
        if bytes.is_null() {
            return null_mut();
        }

        // The backend borrows the modified UTF-8 key and returns a static ASCII
        // string (including the empty extension), or null for a miss.
        let result = mail_mime_catalog_v1(bytes, reverse == JNI_TRUE);
        jni.ReleaseStringUTFChars.unwrap()(env, key, bytes);
        if result.is_null() {
            null_mut()
        } else {
            jni.NewStringUTF.unwrap()(env, result)
        }
    }
}
