use core::{ffi::c_void, ptr::null_mut};

use jni_sys::{jclass, jint, jsize, jstring, JNIEnv};

use crate::buffers::{env_table, throw_new};

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeHeaderChecker_validate(
    env: *mut JNIEnv, _: jclass, name: jstring, value: jstring,
) -> jni_sys::jlong {
    use crate::mime_decode::with_text;
    unsafe {
        with_text(env, name, -1, |name| {
            with_text(env, value, -1, |value| match mail_backend::check_generated_header(name, value) {
                Ok(()) => 0,
                Err((issue, index)) => ((issue as i64) << 32) | index as i64,
            })
        })
    }
}

type Finish = extern "C" fn(*mut c_void, *const u16, usize);

extern "C" {
    fn mail_mime_words_v1(
        data: *const u16,
        length: usize,
        used: i32,
        context: *mut c_void,
        finish: Finish,
    ) -> bool;
}

struct Output {
    env: *mut JNIEnv,
    result: jstring,
}

extern "C" fn finish(context: *mut c_void, data: *const u16, length: usize) {
    // The backend calls this synchronously with a live output and borrowed UTF-16.
    unsafe {
        let out = &mut *context.cast::<Output>();
        let Ok(length) = jsize::try_from(length) else {
            throw_new(
                out.env,
                c"java/lang/OutOfMemoryError",
                c"MIME header exceeds maximum string size",
            );
            return;
        };
        out.result = env_table(out.env).NewString.unwrap()(out.env, data, length);
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeParameterEncoder_formatFields(
    env: *mut JNIEnv, _: jclass, fields: jstring, body_structure: jni_sys::jboolean,
) -> jstring {
    unsafe {
        crate::mime_decode::with_text(env, fields, null_mut(), |input| {
            let Some(units) = mail_backend::format_mime_fields(input, body_structure != 0) else {
                throw_new(env, c"java/lang/UnsupportedOperationException", c"Parameter name too long");
                return null_mut();
            };
            let mut out = Output { env, result: null_mut() };
            finish((&mut out as *mut Output).cast(), units.as_ptr(), units.len());
            out.result
        })
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_MimeHeaderEncoder_encodeHeader(
    env: *mut JNIEnv,
    _owner: jclass,
    used: jint,
    value: jstring,
) -> jstring {
    unsafe {
        let jni = env_table(env);
        let length = jni.GetStringLength.unwrap()(env, value) as usize;
        let data = jni.GetStringChars.unwrap()(env, value, null_mut());
        if data.is_null() {
            return null_mut();
        }

        let mut out = Output { env, result: null_mut() };
        let encoded = mail_mime_words_v1(data, length, used, (&mut out as *mut Output).cast(), finish);
        jni.ReleaseStringChars.unwrap()(env, value, data);
        if encoded {
            out.result
        } else {
            value
        }
    }
}
