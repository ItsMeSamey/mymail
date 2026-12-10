use core::ffi::{c_void, CStr};
use core::ptr::null_mut;

use jni_sys::{jboolean, jclass, jint, jintArray, jobject, jsize, jstring, JNIEnv, JNI_TRUE};

extern "C" {
    fn mail_preview_v1(
        input: *const u16,
        length: usize,
        phase: i32,
        unicode_space: bool,
        context: *mut c_void,
        receive: extern "C" fn(*mut c_void, *const u16, usize),
    ) -> bool;
    fn mail_section_spans_v1(
        input: *const u16,
        length: usize,
        context: *mut c_void,
        receive: extern "C" fn(*mut c_void, *const i32, usize),
    ) -> bool;
    fn mail_deflow_v1(
        input: *const u16,
        length: usize,
        del_sp: bool,
        context: *mut c_void,
        receive: extern "C" fn(*mut c_void, *const u16, usize),
    ) -> bool;
}

struct ResultContext {
    env: *mut JNIEnv,
    value: jobject,
}

extern "C" fn text_result(context: *mut c_void, text: *const u16, length: usize) {
    // The backend invokes this synchronously with a live context and borrowed UTF-16.
    unsafe {
        let out = &mut *context.cast::<ResultContext>();
        out.value = ((**out.env).NewString.unwrap())(out.env, text, length as jsize);
    }
}

extern "C" fn section_result(context: *mut c_void, spans: *const i32, length: usize) {
    // The backend invokes this synchronously with a live context and borrowed triples.
    unsafe {
        let out = &mut *context.cast::<ResultContext>();
        let jni = &**out.env;
        let array = (jni.NewIntArray.unwrap())(out.env, length as jsize);
        if !array.is_null() {
            (jni.SetIntArrayRegion.unwrap())(out.env, array, 0, length as jsize, spans);
        }
        out.value = array;
    }
}

unsafe fn throw_allocation_error(env: *mut JNIEnv, message: &CStr) {
    unsafe { crate::buffers::throw_new(env, c"java/lang/OutOfMemoryError", message) }
}

#[cfg(feature = "message-preview")]
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_extractors_PreviewTextBackend_clean(
    env: *mut JNIEnv,
    _owner: jclass,
    text: jstring,
    phase: jint,
    unicode_space: jboolean,
) -> jstring {
    unsafe {
        let jni = &**env;
        let length = (jni.GetStringLength.unwrap())(env, text);
        let input = (jni.GetStringChars.unwrap())(env, text, null_mut());
        if input.is_null() {
            return null_mut();
        }
        // Unchanged previews reuse the original Java string without a callback.
        let mut out = ResultContext { env, value: text };
        let ok = mail_preview_v1(
            input,
            length as usize,
            phase,
            unicode_space == JNI_TRUE,
            (&mut out as *mut ResultContext).cast(),
            text_result,
        );
        (jni.ReleaseStringChars.unwrap())(env, text, input);
        if !ok {
            throw_allocation_error(env, c"Cannot allocate message text");
            return null_mut();
        }
        out.value
    }
}

#[cfg(feature = "message-preview")]
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_html_EmailSectionExtractor_sectionSpans(
    env: *mut JNIEnv,
    _owner: jclass,
    text: jstring,
) -> jintArray {
    unsafe {
        let jni = &**env;
        let length = (jni.GetStringLength.unwrap())(env, text);
        let input = (jni.GetStringChars.unwrap())(env, text, null_mut());
        if input.is_null() {
            return null_mut();
        }
        let mut out = ResultContext { env, value: null_mut() };
        let ok = mail_section_spans_v1(
            input,
            length as usize,
            (&mut out as *mut ResultContext).cast(),
            section_result,
        );
        (jni.ReleaseStringChars.unwrap())(env, text, input);
        if !ok {
            throw_allocation_error(env, c"Cannot allocate message text");
            return null_mut();
        }
        out.value
    }
}

#[cfg(feature = "flowed-body")]
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_mail_internet_FlowedMessageUtils_reconstruct(
    env: *mut JNIEnv,
    _owner: jclass,
    input: jstring,
    del_sp: jboolean,
) -> jstring {
    unsafe {
        let jni = &**env;
        let length = (jni.GetStringLength.unwrap())(env, input);
        let chars = (jni.GetStringChars.unwrap())(env, input, null_mut());
        if chars.is_null() {
            return null_mut();
        }
        let mut out = ResultContext { env, value: null_mut() };
        let ok = mail_deflow_v1(
            chars,
            length as usize,
            del_sp == JNI_TRUE,
            (&mut out as *mut ResultContext).cast(),
            text_result,
        );
        (jni.ReleaseStringChars.unwrap())(env, input, chars);
        if !ok {
            throw_allocation_error(env, c"Cannot allocate flowed message body");
        }
        out.value
    }
}
