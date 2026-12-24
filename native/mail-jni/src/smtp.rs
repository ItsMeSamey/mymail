//! SMTP reply policy and enhanced prefix bridge.

use jni_sys::{jbyte, jbyteArray, jint, jobject, JNIEnv};
use mail_backend::smtp::Reply;

use crate::buffers::env_table;

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_SmtpStatusBackend_authPlanV1(
    _env: *mut JNIEnv,
    _owner: jobject,
    mode: jint,
    facts: jint,
) -> jint {
    mail_backend::smtp::wire::auth_plan_v1(mode, facts)
}

// Endpoints represent all out-of-range codes. Load once, not once per recipient.
static REPLIES: [u8; 601] = {
    let mut table = [0; 601];
    let mut code = 0;
    while code < table.len() {
        table[code] = Reply::classify(code as i32).wire_v1();
        code += 1;
    }
    table
};

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_SmtpStatusBackend_repliesV1(
    env: *mut JNIEnv,
    _owner: jobject,
) -> jbyteArray {
    unsafe { load(env, &REPLIES) }
}

pub(super) unsafe fn load(env: *mut JNIEnv, table: &'static [u8]) -> jbyteArray {
    let len = table.len() as jint;
    unsafe {
        let jni = env_table(env);
        let bytes = jni.NewByteArray.unwrap()(env, len);
        if !bytes.is_null() {
            jni.SetByteArrayRegion.unwrap()(env, bytes, 0, len, table.as_ptr().cast::<jbyte>());
        }
        bytes
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_SmtpStatusBackend_responseV1(
    env: *mut JNIEnv,
    _owner: jobject,
    input: jbyteArray,
    offset: jint,
    length: jint,
    mode: jint,
    state: jni_sys::jintArray,
) -> jint {
    use mail_backend::smtp::wire::{scan_reply, RESPONSE_WIDTH};
    unsafe {
        let jni = env_table(env);
        if input.is_null() || state.is_null() || offset < 0 || length <= 0
            || jni.GetArrayLength.unwrap()(env, state) != RESPONSE_WIDTH as i32
        {
            return -1;
        }
        let size = jni.GetArrayLength.unwrap()(env, input);
        if size > 4096 || offset > size - length { return -1; }
        let mut words = [0; RESPONSE_WIDTH];
        jni.GetIntArrayRegion.unwrap()(env, state, 0, RESPONSE_WIDTH as i32, words.as_mut_ptr());
        if crate::buffers::exception_pending(env) { return -1; }
        let ptr = jni.GetPrimitiveArrayCritical.unwrap()(env, input, core::ptr::null_mut());
        if ptr.is_null() { return -1; }
        let fragment = core::slice::from_raw_parts(ptr.cast::<u8>().add(offset as usize), length as usize);
        let step = scan_reply(&mut words, mode, fragment);
        jni.ReleasePrimitiveArrayCritical.unwrap()(env, input, ptr, jni_sys::JNI_ABORT);
        jni.SetIntArrayRegion.unwrap()(env, state, 0, RESPONSE_WIDTH as i32, words.as_ptr());
        step as i32
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_SmtpStatusBackend_envelopeV1(
    env: *mut JNIEnv, _owner: jobject, address: jni_sys::jstring,
    sender: jni_sys::jboolean, utf8: jni_sys::jboolean, eight_bit: jni_sys::jboolean,
) -> jni_sys::jstring {
    unsafe {
        crate::jvm_text::with_units(env, address, |units| {
            mail_backend::smtp::envelope::command(units, sender != 0, utf8 != 0, eight_bit != 0)
        }).and_then(|command| crate::jvm_text::write(env, command)).unwrap_or(core::ptr::null_mut())
    }
}
