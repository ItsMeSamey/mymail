use core::ffi::{c_void, CStr};
use core::ptr::null_mut;

use jni_sys::{jboolean, jclass, jobject, jsize, jstring, JNIEnv, JNI_TRUE};

extern "C" {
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

unsafe fn throw_allocation_error(env: *mut JNIEnv, message: &CStr) {
    unsafe { crate::buffers::throw_new(env, c"java/lang/OutOfMemoryError", message) }
}

#[cfg(feature = "message-preview")]
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_extractors_PreviewTextBackend_excerptV1(
    env: *mut JNIEnv, _: jclass, text: jstring, html: jboolean, unicode_space: jboolean,
) -> jstring {
    unsafe {
        let plan = crate::jvm_text::with_units(env, text, |units| {
            mail_backend::AndroidPreview::new(units, html == JNI_TRUE, unicode_space == JNI_TRUE)
        });
        let result = plan.and_then(mail_backend::AndroidPreview::render).and_then(|units| {
            // Do not pass the final 512-unit Java excerpt through UTF-8:
            // truncation can intentionally leave one high surrogate.
            let len = jsize::try_from(units.len()).ok()?;
            let output = ((**env).NewString.unwrap())(env, units.as_ptr(), len);
            (!output.is_null()).then_some(output)
        });
        crate::jvm_text::finish(env, result)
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
