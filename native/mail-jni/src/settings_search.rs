//! Rank an activity-owned localized catalog; no JVM reference is retained.
use crate::{buffers::{env_table, exception_pending}, jvm_text::{finish, with_units, write}};
use core::{ptr::null_mut, slice};
use jni_sys::{jclass, jint, jintArray, jobjectArray, jstring, jvalue, JNIEnv, JNI_ABORT};
use mail_backend::settings_session::search::{project_history, rank_folded_utf16, HISTORY_LIMIT, MAX_RESULTS};

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_ui_settings_general_SettingsSearchNative_navigationV1(
    _: *mut JNIEnv, _: jclass, phase: jint, input: jint, facts: jint,
) -> jint {
    mail_backend::settings_session::search_navigation::transition(phase, input, facts)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_activity_setup_CompositionEditorPolicy_tablesV1(
    env: *mut JNIEnv, _: jni_sys::jobject,
) -> jintArray {
    let table = mail_backend::settings_session::composition::tables();
    let jni = env_table(env);
    let output = jni.NewIntArray.unwrap()(env, table.len() as jint);
    if !output.is_null() { jni.SetIntArrayRegion.unwrap()(env, output, 0, table.len() as jint, table.as_ptr()); }
    output
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_settings_general_SettingsSearchNative_accountV1(
    env: *mut JNIEnv, _: jclass, section: jint,
) -> jstring {
    let Some(schema) = mail_backend::account_state::preferences::schema(section) else { return null_mut(); };
    finish(env, write(env, schema))
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_settings_general_SettingsSearchNative_controlsV1(
    env: *mut JNIEnv, _: jclass,
) -> jstring {
    let Some(schema) = mail_backend::settings_session::controls::schema() else { return null_mut(); };
    finish(env, write(env, schema))
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_settings_general_SettingsSearchNative_rankV1(
    env: *mut JNIEnv,
    _: jclass,
    catalog: jstring,
    row_ends: jintArray,
    needle: jstring,
    query_length: jint,
) -> jintArray {
    if row_ends.is_null() { return null_mut(); }
    let jni = env_table(env);
    let n = jni.GetArrayLength.unwrap()(env, row_ends) as usize;
    if n > isize::MAX as usize / core::mem::size_of::<jint>() { return null_mut(); }
    let mut result = [0; MAX_RESULTS];
    let ranked = with_units(env, catalog, |catalog| with_units(env, needle, |needle| {
        if n == 0 { return Some(0); }
        // Not a critical borrow: Android is free to copy the small immutable offset table.
        let ptr = jni.GetIntArrayElements.unwrap()(env, row_ends, null_mut());
        if ptr.is_null() { return None; }
        let ends = slice::from_raw_parts(ptr, n);
        let count = if ends.last().and_then(|&end| usize::try_from(end).ok()) == Some(catalog.len())
            && ends[0] > 0 && ends.windows(2).all(|pair| pair[0] < pair[1])
        {
            let rows = ends.iter().scan(0, |start, &end| {
                let end = end as usize;
                let row = &catalog[*start..end];
                *start = end;
                Some(row)
            });
            rank_folded_utf16(rows, needle, query_length).zip(&mut result).map(|(row, out)| {
                *out = row as jint;
            }).count()
        } else { 0 };
        jni.ReleaseIntArrayElements.unwrap()(env, row_ends, ptr, JNI_ABORT);
        Some(count)
    }));
    let Some(count) = ranked else { return null_mut(); };
    let out = jni.NewIntArray.unwrap()(env, count as jint);
    if count != 0 && !out.is_null() {
        jni.SetIntArrayRegion.unwrap()(env, out, 0, count as jint, result.as_ptr());
    }
    out
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_activity_ManageIdentities_orderV1(
    _: *mut JNIEnv, _: jni_sys::jobject, size: jint, index: jint, operation: jint,
) -> jint {
    mail_backend::account_state::identity_order::wire(size, index, operation)
}

/// Borrow the same JVM strings when reading or returning an edited slot order.
/// String.equals is final and compares raw UTF-16 units without case folding.
#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_ui_settings_general_SettingsSearchNative_historyV1(
    env: *mut JNIEnv,
    _: jclass,
    stored: jobjectArray,
    query: jstring,
) -> jobjectArray {
    let jni = env_table(env);
    if stored.is_null() || (!query.is_null() && jni.GetStringLength.unwrap()(env, query) == 0) {
        return null_mut();
    }
    let size = jni.GetArrayLength.unwrap()(env, stored) as usize;
    if size > HISTORY_LIMIT { return null_mut(); }
    let mut slots = [None; HISTORY_LIMIT];
    for (index, slot) in slots.iter_mut().take(size).enumerate() {
        let term = jni.GetObjectArrayElement.unwrap()(env, stored, index as jint);
        if exception_pending(env) { return null_mut(); }
        if !term.is_null() && jni.GetStringLength.unwrap()(env, term) != 0 {
            *slot = Some(term);
        }
    }
    // At most five term references and the class; JNI releases these on return.
    let string = jni.FindClass.unwrap()(env, c"java/lang/String".as_ptr());
    if string.is_null() { return null_mut(); }
    let edit = (!query.is_null()).then_some(query);
    let equals = if edit.is_some() {
        let method = jni.GetMethodID.unwrap()(env, string, c"equals".as_ptr(), c"(Ljava/lang/Object;)Z".as_ptr());
        if method.is_null() { return null_mut(); }
        method
    } else { null_mut() };
    let Some(history) = project_history(slots, edit, |query, previous| {
        let args = [jvalue { l: previous }];
        let matches = jni.CallBooleanMethodA.unwrap()(env, query, equals, args.as_ptr());
        (!exception_pending(env)).then_some(matches != 0)
    }) else { return null_mut(); };
    let count = history.iter().flatten().count() as jint;
    let out = jni.NewObjectArray.unwrap()(env, count, string, null_mut());
    if out.is_null() { return null_mut(); }
    for (index, term) in history.into_iter().flatten().enumerate() {
        jni.SetObjectArrayElement.unwrap()(env, out, index as jint, term);
        if exception_pending(env) { return null_mut(); }
    }
    out
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_legacy_activity_IdentityEditorPolicy_tableV1(
    env: *mut JNIEnv, _: jni_sys::jobject,
) -> jintArray {
    let table = mail_backend::settings_session::identity_editor::table();
    let jni = env_table(env);
    let array = jni.NewIntArray.unwrap()(env, table.len() as jint);
    if !array.is_null() { jni.SetIntArrayRegion.unwrap()(env, array, 0, table.len() as jint, table.as_ptr()); }
    array
}
