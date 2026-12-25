use super::{env_table, finish, read, write};
use crate::buffers::exception_pending;
use jni_sys::{jboolean, jobject, jstring, jvalue, JNIEnv, JNI_TRUE};
use mail_backend::reader_extract::extended::project;
use std::ptr::null_mut;

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_view_ExtendedProjection_project(
    env: *mut JNIEnv, owner: jobject, html: jstring, css: jstring, id: jstring, blocked: jboolean,
) -> jstring {
    let result = (|| {
        let jni = env_table(env);
        let class = jni.GetObjectClass.unwrap()(env, owner);
        if class.is_null() { return None; }
        let method = jni.GetMethodID.unwrap()(env, class, c"visit".as_ptr(), c"(Ljava/lang/String;I)Z".as_ptr());
        jni.DeleteLocalRef.unwrap()(env, class);
        if method.is_null() { return None; }
        // Never hold Java string characters during callbacks. Cancellation
        // leaves the JVM exception pending and discards the private plan.
        let document = project(&read(env, html)?, &read(env, css)?, &read(env, id)?, blocked == JNI_TRUE, |s, i| {
            let text = match s { Some(s) => write(env, s)?, None => null_mut() };
            let args = [jvalue { l: text }, jvalue { i }];
            let ok = jni.CallBooleanMethodA.unwrap()(env, owner, method, args.as_ptr());
            if !text.is_null() { jni.DeleteLocalRef.unwrap()(env, text); }
            (!exception_pending(env)).then_some(ok == JNI_TRUE)
        })?;
        write(env, document)
    })();
    finish(env, result)
}
