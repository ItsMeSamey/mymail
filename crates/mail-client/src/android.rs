//! The Kotlin worker owns the session. No native handles cross JNI.
use jni::{
    objects::{JClass, JObjectArray, JString},
    sys::jstring,
    JNIEnv,
};
use std::cell::RefCell;

thread_local! { static CLIENT: RefCell<super::Client> = RefCell::new(super::Client::default()); }

#[no_mangle]
pub extern "system" fn Java_app_smallthingz_bettermail_MailEngine_request(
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
pub extern "system" fn Java_app_smallthingz_bettermail_MailEngine_credentials(
    env: JNIEnv,
    _: JClass,
) -> jstring {
    let data = CLIENT.with(|client| client.borrow().credentials());
    env.new_string(data)
        .map_or(std::ptr::null_mut(), |s| s.into_raw())
}

#[no_mangle]
pub extern "system" fn Java_app_smallthingz_bettermail_MailEngine_finishRead(
    _: JNIEnv,
    _: JClass,
) -> jni::sys::jboolean {
    CLIENT.with(|client| client.borrow_mut().finish_read().into())
}

// Avoid JSON escaping, modified UTF-8 and reparsing large documents on Android.
#[no_mangle]
pub extern "system" fn Java_app_smallthingz_bettermail_MailEngine_page(
    mut env: JNIEnv,
    _: JClass,
    input: JString,
    payloads: JObjectArray,
) -> jstring {
    let Ok(text) = env.get_string(&input) else {
        return std::ptr::null_mut();
    };
    let mut view = CLIENT.with(|client| client.borrow_mut().request_value(&String::from(text)));
    for (index, key) in ["body", "rich", "data"].iter().enumerate() {
        if let Some(serde_json::Value::String(data)) = view.get_mut(*key) {
            if data.len() < 4096 {
                continue;
            }
            let result = env.byte_array_from_slice(data.as_bytes())
                .and_then(|bytes| env.set_object_array_element(&payloads, index as i32, bytes));
            if result.is_err() {
                return std::ptr::null_mut();
            }
            *data = String::new();
        }
    }
    env.new_string(view.to_string())
        .map_or(std::ptr::null_mut(), |s| s.into_raw())
}
