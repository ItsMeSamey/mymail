//! Only a fixed UUID plan or two UUID bit words cross JNI.
use crate::buffers::env_table;
use jni_sys::{jboolean, jint, jlong, jlongArray, jobject, JNIEnv, JNI_TRUE};
use mail_backend::local_query::legacy_row_id;
use std::ptr::null_mut;

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_core_architecture_model_LegacyRowIdCodec_planV1(
    env: *mut JNIEnv, _: jobject, tag: jint,
) -> jlongArray {
    let Some(plan) = u16::try_from(tag).ok().and_then(legacy_row_id::plan) else { return null_mut(); };
    let jni = env_table(env);
    let output = jni.NewLongArray.unwrap()(env, 5);
    if !output.is_null() {
        jni.SetLongArrayRegion.unwrap()(env, output, 0, 5, plan.as_ptr());
    }
    output
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_core_architecture_model_LegacyRowIdCodec_decodeV1(
    _: *mut JNIEnv, _: jobject, upper: jlong, lower: jlong, marker_only: jboolean,
) -> jlong {
    if marker_only == JNI_TRUE {
        legacy_row_id::is_legacy(upper, lower) as i64
    } else {
        legacy_row_id::decode(upper, lower)
    }
}
