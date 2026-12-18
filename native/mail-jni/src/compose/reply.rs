//! Exact UTF-16 equality, including unpaired surrogates. No names or addresses
//! outlive this synchronous call. Pending exceptions abort publication.
use crate::buffers::{env_table, exception_pending, throw_new};
use crate::jvm_text::with_units;
use jni_sys::{jboolean, jclass, jint, jobject, jobjectArray, jvalue, JNIEnv, JNI_TRUE};
use mail_backend::compose_recipients::reply;

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_helper_ReplyToParser_candidate(
    env: *mut JNIEnv, _: jclass, reply: jobjectArray, list: jobjectArray, from: jobjectArray,
) -> jobjectArray {
    let groups = [reply, list, from];
    if groups.iter().any(|v| v.is_null()) {
        throw_new(env, c"java/lang/NullPointerException", c"Missing source recipients");
        return std::ptr::null_mut();
    }
    let length = |array| env_table(env).GetArrayLength.unwrap()(env, array) as usize;
    groups[reply::candidate(length(reply), length(list))]
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_helper_ReplyToParser_expand(
    env: *mut JNIEnv, _: jclass, rows: jobject, probe: jboolean, initial: jint, from: jint, to: jint, cc: jint,
) -> jboolean {
    let jni = env_table(env);
    let class = jni.GetObjectClass.unwrap()(env, rows);
    if class.is_null() { return 0; }
    let key = jni.GetMethodID.unwrap()(env, class, c"key".as_ptr(), c"(IIZ)Ljava/lang/String;".as_ptr());
    if key.is_null() { return 0; }
    let add = jni.GetMethodID.unwrap()(env, class, c"add".as_ptr(), c"(IIZ)V".as_ptr());
    jni.DeleteLocalRef.unwrap()(env, class);
    if add.is_null() { return 0; }
    let args = |g: usize, i: usize, flag: bool| [jvalue { i: g as jint }, jvalue { i: i as jint }, jvalue { z: flag.into() }];
    let field = |g, i, name| {
        let text = jni.CallObjectMethodA.unwrap()(env, rows, key, args(g, i, name).as_ptr());
        if exception_pending(env) { return Err(()); }
        if text.is_null() { return Ok(None); }
        let units = with_units(env, text, |s| Some(s.to_vec()));
        jni.DeleteLocalRef.unwrap()(env, text);
        units.map(Some).ok_or(())
    };
    let lengths = [initial, from, to, cc].map(|n| n.max(0) as usize);
    let result = reply::select(lengths, probe == JNI_TRUE, |g, i| {
        let Some(address) = field(g, i, false)? else { return Ok(None); };
        Ok(Some((address, field(g, i, true)?)))
    }, |g, i, copy| {
        jni.CallVoidMethodA.unwrap()(env, rows, add, args(g, i, copy).as_ptr());
        if exception_pending(env) { Err(()) } else { Ok(()) }
    });
    match result {
        Ok(multiple) => multiple.into(),
        Err(()) => {
            throw_new(env, c"java/lang/OutOfMemoryError", c"Cannot compare reply recipients");
            0
        }
    }
}
