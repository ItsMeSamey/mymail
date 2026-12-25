use super::{env_table, read, write};
use crate::buffers::{exception_pending, throw_new};
use jni_sys::{jint, jobject, jstring, jvalue, JNIEnv};
use mail_backend::html_conversion::readable;
use std::ptr::null_mut;

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_view_ReadableMessage_previewV1(
    env: *mut JNIEnv, _: jobject, html: jstring,
) -> jstring {
    let result = read(env, html).and_then(|source| write(env, readable::preview(&source)));
    super::finish(env, result)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_view_ReadableMessage_render(
    env: *mut JNIEnv, owner: jobject, html: jstring,
) {
    let result = (|| {
        let jni = env_table(env);
        let class = jni.GetObjectClass.unwrap()(env, owner);
        if class.is_null() { return None; }
        let method = jni.GetMethodID.unwrap()(env, class, c"publish".as_ptr(), c"(Ljava/lang/String;II)V".as_ptr());
        jni.DeleteLocalRef.unwrap()(env, class);
        if method.is_null() { return None; }
        let publish = |s: jstring, start: jint, end: jint| {
            let args = [jvalue { l: s }, jvalue { i: start }, jvalue { i: end }];
            jni.CallVoidMethodA.unwrap()(env, owner, method, args.as_ptr());
            if !s.is_null() { jni.DeleteLocalRef.unwrap()(env, s); }
            !exception_pending(env)
        };
        let scene = readable::prepare(&read(env, html)?, || publish(null_mut(), -1, -1))?;
        if !publish(write(env, scene.text)?, -1, -1) { return None; }
        for (span, target) in scene.links {
            let start = jint::try_from(span.start).ok()?;
            let end = jint::try_from(span.end).ok()?;
            if !publish(write(env, target)?, start, end) { return None; }
        }
        Some(())
    })();
    if result.is_none() {
        throw_new(env, c"java/lang/OutOfMemoryError", c"Cannot project reader text");
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_view_ReadableMessage_flow(
    env: *mut JNIEnv, owner: jobject, html: jstring, generated: jni_sys::jboolean,
) -> jni_sys::jboolean {
    let Some(source) = read(env, html) else { return 0; };
    let Some(runs) = mail_backend::html_conversion::flow::layout(&source, generated != 0) else { return 0; };
    let jni = env_table(env);
    let class = jni.GetObjectClass.unwrap()(env, owner);
    if class.is_null() { return 0; }
    let method = jni.GetMethodID.unwrap()(env, class, c"appendRun".as_ptr(),
        c"(Ljava/lang/String;ILjava/lang/String;)V".as_ptr());
    jni.DeleteLocalRef.unwrap()(env, class);
    if method.is_null() { return 0; }
    for run in runs {
        let Some(text) = write(env, run.text) else { return 0; };
        let target = match run.target {
            Some(url) => match write(env, url) { Some(s) => s, None => return 0 },
            None => null_mut(),
        };
        let args = [jvalue { l: text }, jvalue { i: run.flags }, jvalue { l: target }];
        jni.CallVoidMethodA.unwrap()(env, owner, method, args.as_ptr());
        jni.DeleteLocalRef.unwrap()(env, text);
        if !target.is_null() { jni.DeleteLocalRef.unwrap()(env, target); }
        if exception_pending(env) { return 0; }
    }
    1
}
