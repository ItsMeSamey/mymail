use core::ffi::c_void;
use core::ptr::null_mut;
use jni_sys::{jboolean, jint, jintArray, jlong, jobject, jstring, JNIEnv, JNI_TRUE};

extern "C" {
    fn mail_reader_css_declarations_v1(
        text: *const u16,
        len: usize,
        output: *mut i32,
        capacity: usize,
    ) -> usize;
    fn mail_thread_headers_v1(
        references: *const u16,
        references_len: i32,
        reply: *const u16,
        reply_len: i32,
        context: *mut c_void,
        receive: unsafe extern "C" fn(*mut c_void, *const i32, i32),
    );
    fn mail_reader_refile_capabilities_v1(
        can_move: bool,
        can_copy: bool,
        current: i64,
        archive: i64,
        spam: i64,
    ) -> u8;
}

unsafe fn throw_oom_if_clear(env: *mut JNIEnv, message: &[u8]) {
    crate::buffers::throw_new(
        env,
        c"java/lang/OutOfMemoryError",
        core::ffi::CStr::from_bytes_with_nul_unchecked(message),
    );
}

#[cfg(feature = "reader-css")]
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_view_AuthoredTextContrast_declarationRanges(
    env: *mut JNIEnv,
    _owner: jobject,
    css: jstring,
) -> jintArray {
    let jni = &**env;
    let length = jni.GetStringLength.unwrap()(env, css) as usize;
    let text = jni.GetStringChars.unwrap()(env, css, null_mut());
    if text.is_null() {
        throw_oom_if_clear(env, b"Cannot read CSS declarations\0");
        return null_mut();
    }

    let mut local = [0; 64];
    let count = mail_reader_css_declarations_v1(text, length, local.as_mut_ptr(), local.len());
    let result = if count == 0 {
        null_mut()
    } else {
        jni.NewIntArray.unwrap()(env, count as jint)
    };
    if !result.is_null() {
        if count <= local.len() {
            jni.SetIntArrayRegion.unwrap()(env, result, 0, count as jint, local.as_ptr());
        } else {
            let words = jni.GetIntArrayElements.unwrap()(env, result, null_mut());
            if words.is_null() {
                throw_oom_if_clear(env, b"Cannot write CSS declarations\0");
            } else {
                mail_reader_css_declarations_v1(text, length, words, count);
                jni.ReleaseIntArrayElements.unwrap()(env, result, words, 0);
            }
        }
    }
    jni.ReleaseStringChars.unwrap()(env, css, text);
    result
}

struct ThreadOutput {
    env: *mut JNIEnv,
    result: jintArray,
}

unsafe extern "C" fn receive_thread_spans(context: *mut c_void, spans: *const i32, count: i32) {
    let output = &mut *context.cast::<ThreadOutput>();
    let env = output.env;
    let jni = &**env;
    output.result = jni.NewIntArray.unwrap()(env, count);
    if count != 0 && !output.result.is_null() {
        jni.SetIntArrayRegion.unwrap()(env, output.result, 0, count, spans);
    }
}

#[cfg(feature = "thread-headers")]
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_ThreadHeaderBackend_spans(
    env: *mut JNIEnv,
    _owner: jobject,
    refs: jstring,
    reply: jstring,
) -> jintArray {
    let jni = &**env;
    let length = |string: jstring| {
        if string.is_null() {
            0
        } else {
            jni.GetStringLength.unwrap()(env, string)
        }
    };
    let chars = |string, len| {
        if len == 0 {
            core::ptr::null()
        } else {
            jni.GetStringChars.unwrap()(env, string, null_mut())
        }
    };

    let refs_len = length(refs);
    let reply_len = length(reply);
    let refs_text = chars(refs, refs_len);
    if refs_len != 0 && refs_text.is_null() {
        return null_mut();
    }

    let reply_text = chars(reply, reply_len);
    let mut output = ThreadOutput {
        env,
        result: null_mut(),
    };
    if reply_len == 0 || !reply_text.is_null() {
        mail_thread_headers_v1(
            refs_text,
            refs_len,
            reply_text,
            reply_len,
            (&mut output as *mut ThreadOutput).cast(),
            receive_thread_spans,
        );
    }
    if !reply_text.is_null() {
        jni.ReleaseStringChars.unwrap()(env, reply, reply_text);
    }
    if !refs_text.is_null() {
        jni.ReleaseStringChars.unwrap()(env, refs, refs_text);
    }
    output.result
}

#[cfg(feature = "reader-refile")]
#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_feature_mail_message_reader_ui_NativeMessageCapability_refile(
    _env: *mut JNIEnv,
    _owner: jobject,
    can_move: jboolean,
    can_copy: jboolean,
    current: jlong,
    archive: jlong,
    spam: jlong,
) -> jint {
    unsafe {
        mail_reader_refile_capabilities_v1(
            can_move == JNI_TRUE,
            can_copy == JNI_TRUE,
            current,
            archive,
            spam,
        )
    }
    .into()
}
