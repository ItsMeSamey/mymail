//! The Kotlin worker owns the session. No native handles cross JNI.
use jni::{
    objects::{JClass, JString},
    sys::jstring,
    JNIEnv,
};
use std::cell::RefCell;

thread_local! { static CLIENT: RefCell<super::Client> = RefCell::new(super::Client::default()); }

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_android_MailEngine_request(
    mut env: JNIEnv,
    _: JClass,
    input: JString,
) -> jstring {
    let Ok(text) = env.get_string(&input) else {
        return std::ptr::null_mut();
    };
    let reply = CLIENT.with(|client| client.borrow_mut().request(&String::from(text)));
    env.new_string(reply)
        .map_or(std::ptr::null_mut(), |s| s.into_raw())
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_android_MailEngine_credentials(
    env: JNIEnv,
    _: JClass,
) -> jstring {
    let data = CLIENT.with(|client| client.borrow().credentials());
    env.new_string(data)
        .map_or(std::ptr::null_mut(), |s| s.into_raw())
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_android_MailEngine_finishRead(
    _: JNIEnv,
    _: JClass,
) -> jni::sys::jboolean {
    CLIENT.with(|client| client.borrow_mut().finish_read().into())
}
