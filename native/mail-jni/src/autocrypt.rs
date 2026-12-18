use core::ptr::null_mut;
use jni_sys::{jbyteArray, jint, jintArray, jobject, jstring, JNIEnv};
use mail_backend::autocrypt;
use crate::{buffers::{env_table, throw_new}, mime_decode::with_text};

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_autocrypt_AutocryptGrammar_spansV1(
    env: *mut JNIEnv, _: jobject, header: jstring,
) -> jintArray {
    let Some(rows) = (unsafe { with_text(env, header, None, autocrypt::spans) }) else {
        if !unsafe { crate::buffers::exception_pending(env) } {
            unsafe { throw_new(env, c"java/lang/OutOfMemoryError", c"Allocating Autocrypt header spans") };
        }
        return null_mut();
    };
    let Ok(n) = jint::try_from(rows.len()) else {
        unsafe { throw_new(env, c"java/lang/OutOfMemoryError", c"Autocrypt header spans exceed array limit") };
        return null_mut();
    };
    unsafe {
        let table = env_table(env);
        let out = table.NewIntArray.unwrap()(env, n);
        if !out.is_null() && n != 0 {
            table.SetIntArrayRegion.unwrap()(env, out, 0, n, rows.as_ptr());
        }
        out
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_autocrypt_AutocryptGrammar_admissionV1(
    env: *mut JNIEnv, _: jobject,
) -> jbyteArray {
    let rows = autocrypt::admission_table();
    unsafe {
        let table = env_table(env);
        let n = rows.len() as jint;
        let out = table.NewByteArray.unwrap()(env, n);
        if !out.is_null() {
            table.SetByteArrayRegion.unwrap()(env, out, 0, n, rows.as_ptr().cast());
        }
        out
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_autocrypt_AutocryptGrammar_draftV1(
    env: *mut JNIEnv, _: jobject, bits: jint,
) -> jstring {
    let Some(text) = autocrypt::draft_header(bits as u32) else { return null_mut(); };
    unsafe { env_table(env).NewString.unwrap()(env, text.as_ptr(), text.len() as jint) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_autocrypt_AutocryptGrammar_draftEditorV1(
    env: *mut JNIEnv, _: jobject, header: jstring,
) -> jint {
    unsafe { with_text(env, header, -1, |units| autocrypt::draft_editor(units).map_or(-1, autocrypt::DraftEditor::wire)) }
}
