//! JVM bridge for the native account server form planner.

use core::ptr::null_mut;
use jni_sys::{jclass, jint, jlong, jstring, JNIEnv};

use crate::buffers::env_table;

extern "C" {
    fn mail_server_form_v1(
        protocol: u32,
        auth: u32,
        server: *const u16,
        length: usize,
        port: i64,
        facts: u32,
    ) -> u32;
    fn mail_server_default_ports_v1(protocol: u32) -> u32;
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_feature_account_server_settings_domain_ServerFormNative_submitV1(
    env: *mut JNIEnv,
    _owner: jclass,
    protocol: jint,
    auth: jint,
    server: jstring,
    port: jlong,
    facts: jint,
) -> jint {
    // JNI owns the UTF-16 memory until release; the planner reads it synchronously.
    unsafe {
        let jni = env_table(env);
        let length = jni.GetStringLength.unwrap()(env, server);
        let chars = jni.GetStringChars.unwrap()(env, server, null_mut());
        if chars.is_null() {
            return 0;
        }

        let errors =
            mail_server_form_v1(protocol as u32, auth as u32, chars, length as usize, port, facts as u32);
        jni.ReleaseStringChars.unwrap()(env, server, chars);
        errors as jint
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_feature_account_server_settings_domain_ServerFormNative_defaultPortsV1(
    _env: *mut JNIEnv,
    _owner: jclass,
    protocol: jint,
) -> jint {
    unsafe { mail_server_default_ports_v1(protocol as u32) as jint }
}
