//! No file, HTML, compressed data or layout payload crosses JNI.
use crate::buffers::{env_table, exception_pending};
use jni_sys::{jboolean, jbyteArray, jint, jintArray, jlong, jobject, JNIEnv, JNI_TRUE};
use mail_backend::reader_extract::disk_record::{self as record, Read, HEADER};
use std::ptr::null_mut;

unsafe fn ints(env: *mut JNIEnv, values: &[i32]) -> jintArray {
    let jni = env_table(env);
    let count = values.len() as jint;
    let out = jni.NewIntArray.unwrap()(env, count);
    if !out.is_null() { jni.SetIntArrayRegion.unwrap()(env, out, 0, count, values.as_ptr()); }
    out
}

unsafe fn fixed<const N: usize>(env: *mut JNIEnv, array: jbyteArray) -> Option<[u8; N]> {
    let jni = env_table(env);
    if array.is_null() || jni.GetArrayLength.unwrap()(env, array) != N as jint { return None; }
    let mut bytes = [0; N];
    jni.GetByteArrayRegion.unwrap()(env, array, 0, N as jint, bytes.as_mut_ptr().cast());
    (!exception_pending(env)).then_some(bytes)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_html_cleaner_ProjectionRecord_schemaV1(
    env: *mut JNIEnv, _: jobject,
) -> jintArray {
    ints(env, &[record::FORMAT, record::UNITS, HEADER as i32, record::WIRE, record::FILE])
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_html_cleaner_ProjectionRecord_frameV1(
    env: *mut JNIEnv, _: jobject, first: jint, second: jint, wire: jboolean, prefix: jlong,
) -> jintArray {
    match record::frame(first, second, (wire == JNI_TRUE).then_some(prefix)) {
        Some(plan) => ints(env, &plan),
        None => null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_compat_html_cleaner_ProjectionRecord_wireV1(
    _: *mut JNIEnv, _: jobject, prefix: jlong,
) -> jint {
    record::wire(prefix).unwrap_or(-1)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_compat_html_cleaner_ProjectionRecord_selectV1(
    _: *mut JNIEnv, _: jobject, prefix: jlong, after_wire: jboolean, canonical: jboolean,
) -> jlong {
    match record::select(prefix, after_wire == JNI_TRUE, canonical == JNI_TRUE) {
        None => i64::MIN,
        Some(Read::Wire(n)) => -i64::from(n),
        Some(Read::Legacy) => 0,
        Some(Read::Projected(n)) => i64::from(n),
        Some(Read::Canonical(n)) => i64::from(n) << 32,
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_html_cleaner_ProjectionRecord_headerV1(
    env: *mut JNIEnv, _: jobject, signature: jbyteArray, span: jboolean, count: jint,
) -> jbyteArray {
    let Some(header) = fixed(env, signature).and_then(|s| record::header(&s, span == JNI_TRUE, count))
        else { return null_mut(); };
    let jni = env_table(env);
    let out = jni.NewByteArray.unwrap()(env, HEADER as jint);
    if !out.is_null() {
        jni.SetByteArrayRegion.unwrap()(env, out, 0, HEADER as jint, header.as_ptr().cast());
    }
    out
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_compat_html_cleaner_ProjectionRecord_inspectV1(
    env: *mut JNIEnv, _: jobject, header: jbyteArray, signature: jbyteArray,
) -> jint {
    fixed(env, header).and_then(|h| {
        let signature = fixed(env, signature)?;
        let (len, span) = record::inspect(&h, &signature)?;
        Some((len << 1) | span as jint)
    }).unwrap_or(-1)
}
