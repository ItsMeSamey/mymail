use jni_sys::{jboolean, jclass, jint, jlongArray, JNIEnv, JNI_TRUE};
use mail_backend::compose_recipients::contacts;

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_activity_compose_RecipientLoader_lookup(
    _: *mut JNIEnv, _: jclass, source: jint, readable: jboolean, provider: jboolean,
) -> jint {
    contacts::lookup(source, readable == JNI_TRUE, provider == JNI_TRUE)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_activity_compose_RecipientLoader_rank(
    env: *mut JNIEnv, _: jclass, rows: jlongArray,
) {
    if rows.is_null() { return; }
    let jni = crate::buffers::env_table(env);
    let count = jni.GetArrayLength.unwrap()(env, rows);
    if count < 2 { return; }
    let data = jni.GetLongArrayElements.unwrap()(env, rows, core::ptr::null_mut());
    if data.is_null() { return; }
    // Fresh private array, no JNI calls or borrowed views during the sort.
    contacts::rank(core::slice::from_raw_parts_mut(data, count as usize));
    jni.ReleaseLongArrayElements.unwrap()(env, rows, data, 0);
}
