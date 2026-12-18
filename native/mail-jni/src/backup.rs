//! Versioned backup adapters. Borrowed frames contain declaration versions
//! only. Text is restricted to explicit token codecs, not account fields.
use crate::{buffers::{env_table, exception_pending}, jvm_text::{finish, with_units, write}};
use core::{ptr::null_mut, slice};
use jni_sys::{jboolean, jclass, jint, jintArray, jlongArray, jstring, jobject, jvalue, JNIEnv, JNI_ABORT, JNI_TRUE};
use mail_backend::settings_session::backup::{self, policy, Value};

mod xml_reader;

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_settings_export_SettingsExportViewModel_transitionV1(
    _: *mut JNIEnv, _: jobject, draft: jint, event: jint, facts: jint,
) -> jint {
    policy::export_step(draft, event, facts)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_preferences_Settings_catalogV1(
    env: *mut JNIEnv, _: jclass, group: jint, version: jint,
) -> jstring {
    let Some(records) = backup::describe(group, version) else { return null_mut(); };
    finish(env, write(env, records))
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_preferences_Settings_planV1(
    env: *mut JNIEnv, _: jclass, shape: jintArray, version: jint, target: jint, upgrade: jboolean,
) -> jlongArray {
    if shape.is_null() { return null_mut(); }
    let jni = env_table(env);
    let len = jni.GetArrayLength.unwrap()(env, shape);
    if len == 0 { return jni.NewLongArray.unwrap()(env, 0); }
    if len as usize > isize::MAX as usize / 8 { return null_mut(); }
    let ptr = jni.GetIntArrayElements.unwrap()(env, shape, null_mut());
    if ptr.is_null() { return null_mut(); }
    let program = backup::plan(slice::from_raw_parts(ptr, len as usize), version, (upgrade == JNI_TRUE).then_some(target));
    jni.ReleaseIntArrayElements.unwrap()(env, shape, ptr, JNI_ABORT);
    let Some(steps) = program else { return null_mut(); };
    // At most one step per supplied version. Release the input before any
    // allocation or publication to the VM.
    if steps.len() > len as usize { return null_mut(); }
    let result = jni.NewLongArray.unwrap()(env, steps.len() as jint);
    if !result.is_null() && !steps.is_empty() {
        jni.SetLongArrayRegion.unwrap()(env, result, 0, steps.len() as jint, steps.as_ptr());
        if exception_pending(env) { return null_mut(); }
    }
    result
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_preferences_Settings_tokenV1(
    env: *mut JNIEnv, _: jclass, codec: jint, input: jstring,
) -> jstring {
    let token = with_units(env, input, |raw| backup::normalize(codec, raw));
    match token {
        None => null_mut(),
        Some(Value::Original) => input,
        Some(Value::Token(name)) => finish(env, write(env, name)),
        Some(Value::Order(bytes, count)) => {
            let Ok(order) = core::str::from_utf8(&bytes[..count]) else { return null_mut(); };
            finish(env, write(env, order))
        }
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_preferences_Settings_policyV1(
    env: *mut JNIEnv, _: jclass, which: jint,
) -> jstring {
    let Some(pairs) = policy::table(which) else { return null_mut(); };
    finish(env, write(env, pairs))
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_preferences_Settings_projectV1(
    env: *mut JNIEnv, _: jclass, op: jint, flags: jint, rows: jintArray,
) -> jintArray {
    if rows.is_null() { return null_mut(); }
    let jni = env_table(env);
    let len = jni.GetArrayLength.unwrap()(env, rows) as usize;
    if len > (isize::MAX as usize / 4).saturating_sub(2) { return null_mut(); }
    let result = if len == 0 {
        policy::project(op, flags, &[])
    } else {
        let ptr = jni.GetIntArrayElements.unwrap()(env, rows, null_mut());
        if ptr.is_null() { return null_mut(); }
        let result = policy::project(op, flags, slice::from_raw_parts(ptr, len));
        jni.ReleaseIntArrayElements.unwrap()(env, rows, ptr, JNI_ABORT);
        result
    };
    let Some(words) = result else { return null_mut(); };
    let Ok(count) = jint::try_from(words.len()) else { return null_mut(); };
    let array = jni.NewIntArray.unwrap()(env, count);
    if !array.is_null() && count > 0 {
        jni.SetIntArrayRegion.unwrap()(env, array, 0, count, words.as_ptr());
        if exception_pending(env) { return null_mut(); }
    }
    array
}

/// Synchronous, callback-local edits. No VM arrays/strings are borrowed while
/// the adapter is running. Stop immediately on a Java exception, leaving it
/// pending; the caller owns the unpublished scratch map.
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_preferences_Settings_editV1(
    env: *mut JNIEnv, _: jclass, version: jint, port: jobject,
) -> jboolean {
    if port.is_null() { return 0; }
    let jni = env_table(env);
    let class = jni.GetObjectClass.unwrap()(env, port);
    if class.is_null() { return 0; }
    let visit = jni.GetMethodID.unwrap()(
        env, class, c"visit".as_ptr(), c"(ILjava/lang/String;Ljava/lang/String;I)J".as_ptr(),
    );
    jni.DeleteLocalRef.unwrap()(env, class);
    if visit.is_null() || exception_pending(env) { return 0; }
    let outcome = policy::upgrade(version, |kind, key, token, value| {
        let key = finish(env, write(env, key));
        if key.is_null() { return None; }
        let token = finish(env, write(env, token));
        if token.is_null() {
            jni.DeleteLocalRef.unwrap()(env, key);
            return None;
        }
        let args = [jvalue { i: kind as jint }, jvalue { l: key }, jvalue { l: token }, jvalue { i: value }];
        let answer = jni.CallLongMethodA.unwrap()(env, port, visit, args.as_ptr());
        let failed = exception_pending(env);
        jni.DeleteLocalRef.unwrap()(env, token);
        jni.DeleteLocalRef.unwrap()(env, key);
        (!failed).then_some(answer)
    });
    jboolean::from(outcome.is_some())
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_preferences_Settings_promptsV1(
    _: *mut JNIEnv, _: jclass, incoming: jint, outgoing: jint, flags: jint,
) -> jint {
    policy::prompts(incoming, outgoing, flags)
}
