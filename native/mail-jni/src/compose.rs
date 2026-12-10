use std::{ffi::c_void, ptr};

use jni_sys::{jboolean, jclass, jint, jintArray, jstring, JNIEnv, JNI_TRUE};

#[derive(Clone, Copy)]
#[repr(C)]
struct Span {
    data: *const u16,
    len: usize,
}

type Finish = extern "C" fn(*mut c_void, *const u16, usize);

extern "C" {
    fn mail_prefix_quote_v1(
        attribution: Span,
        body: Span,
        prefix: Span,
        flags: i32,
        context: *mut c_void,
        finish: Finish,
    ) -> bool;
    fn mail_quote_html_points_v1(content: Span, unicode_space: bool, out: *mut i32);
}

struct QuoteResult {
    env: *mut JNIEnv,
    text: jstring,
}

extern "C" fn save_text(context: *mut c_void, data: *const u16, len: usize) {
    // The backend invokes this synchronously while the result and text are live.
    unsafe {
        let result = &mut *context.cast::<QuoteResult>();
        result.text = (**result.env).NewString.unwrap()(result.env, data, len as jint);
    }
}

unsafe fn too_large(env: *mut JNIEnv) {
    unsafe {
        crate::buffers::throw_new(env, c"java/lang/OutOfMemoryError", c"Cannot allocate compose quote");
    }
}

unsafe fn read_span(env: *mut JNIEnv, text: jstring) -> Option<Span> {
    unsafe {
        let len = (**env).GetStringLength.unwrap()(env, text) as usize;
        let data = (**env).GetStringChars.unwrap()(env, text, ptr::null_mut());
        if data.is_null() {
            None
        } else {
            Some(Span { data, len })
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_quote_ComposeQuote_prefixText(
    env: *mut JNIEnv,
    _type: jclass,
    attribution: jstring,
    body: jstring,
    prefix: jstring,
    flags: jint,
) -> jstring {
    let inputs = [attribution, body, prefix];
    let mut spans = [Span { data: ptr::null(), len: 0 }; 3];
    let mut count = 0;
    let mut result = QuoteResult { env, text: ptr::null_mut() };
    unsafe {
        for (input, span) in inputs.into_iter().zip(&mut spans) {
            let Some(acquired) = read_span(env, input) else { break };
            *span = acquired;
            count += 1;
        }
        if count == spans.len()
            && !mail_prefix_quote_v1(
                spans[0],
                spans[1],
                spans[2],
                flags,
                (&mut result as *mut QuoteResult).cast(),
                save_text,
            )
        {
            too_large(env);
        }
        // Release only successfully acquired strings, including on a pending exception.
        for index in (0..count).rev() {
            (**env).ReleaseStringChars.unwrap()(env, inputs[index], spans[index].data);
        }
    }
    result.text
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_message_quote_ComposeQuote_htmlPoints(
    env: *mut JNIEnv,
    _type: jclass,
    content: jstring,
    unicode_space: jboolean,
) -> jintArray {
    unsafe {
        let Some(text) = read_span(env, content) else {
            return ptr::null_mut();
        };
        let mut plan = [0; 3];
        mail_quote_html_points_v1(text, unicode_space == JNI_TRUE, plan.as_mut_ptr());
        (**env).ReleaseStringChars.unwrap()(env, content, text.data);
        let array = (**env).NewIntArray.unwrap()(env, plan.len() as jint);
        if !array.is_null() {
            (**env).SetIntArrayRegion.unwrap()(env, array, 0, plan.len() as jint, plan.as_ptr());
        }
        array
    }
}
