//! Cold MCP scalar and detached attachment wire. No MIME object or account
//! state is borrowed into Rust. The JVM still owns the original JSON values.
use jni_sys::{jbyteArray, jclass, jint, jlong, jstring, JNIEnv};
use mail_backend::mime_transfer::mcp_wire;
use super::{env_table, exception_pending, null_mut, with_text, Vm};

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_mcp_backend_MailTextPages_scalarV1(
    env: *mut JNIEnv, _: jclass, text: jstring, kind: jint,
) -> jlong {
    if text.is_null() { return 0; }
    let jni = env_table(env);
    let len = jni.GetStringLength.unwrap()(env, text);
    let mut units = [0; 128];
    let Some(prefix) = units.get_mut(..len as usize) else { return 0; };
    if len != 0 {
        jni.GetStringRegion.unwrap()(env, text, 0, len, prefix.as_mut_ptr());
        if exception_pending(env) { return 0; }
    }
    mcp_wire::scalar(prefix, kind)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_mcp_backend_MailTextPages_decodeAttachmentV1(
    env: *mut JNIEnv, _: jclass, text: jstring,
) -> jbyteArray {
    if text.is_null() || env_table(env).GetStringLength.unwrap()(env, text) as usize > mcp_wire::WIRE {
        return null_mut();
    }
    let decoded = with_text(env, text, None, mcp_wire::decode_attachment);
    decoded.and_then(|value| Vm(env).bytes(&value).ok()).unwrap_or(null_mut())
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_feature_mcp_backend_MailTextPages_encodeAttachmentV1(
    env: *mut JNIEnv, _: jclass, bytes: jbyteArray,
) -> jbyteArray {
    if bytes.is_null() { return null_mut(); }
    let jni = env_table(env);
    let len = jni.GetArrayLength.unwrap()(env, bytes);
    let mut input = [0; mcp_wire::CHUNK];
    let Some(prefix) = input.get_mut(..len as usize) else { return null_mut(); };
    if len != 0 {
        jni.GetByteArrayRegion.unwrap()(env, bytes, 0, len, prefix.as_mut_ptr().cast());
        if exception_pending(env) { return null_mut(); }
    }
    mcp_wire::encode_attachment(prefix)
        .and_then(|encoded| Vm(env).bytes(&encoded).ok()).unwrap_or(null_mut())
}
