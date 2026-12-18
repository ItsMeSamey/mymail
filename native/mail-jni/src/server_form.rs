//! JVM bridge for the native account server form planner.

use core::ptr::null_mut;
use jni_sys::{jclass, jint, jlong, jstring, JNIEnv};

use crate::buffers::{env_table, exception_pending, throw_new};
use mail_backend::mailbox::{expanded_ipv6, ip_literal, MAX_IP_UNITS};
use core::net::IpAddr;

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

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_feature_account_server_settings_domain_ServerFormNative_literalV1(
    env: *mut JNIEnv, _: jclass, server: jstring,
) -> jstring {
    if server.is_null() { return null_mut(); }
    unsafe {
        let jni = env_table(env);
        let len = jni.GetStringLength.unwrap()(env, server);
        if len <= 0 || len as usize > MAX_IP_UNITS { return null_mut(); }
        let mut units = [0; MAX_IP_UNITS];
        jni.GetStringRegion.unwrap()(env, server, 0, len, units.as_mut_ptr());
        if exception_pending(env) { return null_mut(); }
        match ip_literal(&units[..len as usize]) {
            None => null_mut(),
            Some(IpAddr::V4(_)) => server,
            Some(IpAddr::V6(ip)) => {
                let text = expanded_ipv6(ip);
                let result = jni.NewString.unwrap()(env, text.as_ptr(), text.len() as jint);
                if result.is_null() {
                    throw_new(env, c"java/lang/OutOfMemoryError", c"Cannot allocate IP address");
                }
                result
            }
        }
    }
}
