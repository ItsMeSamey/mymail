//! Account identities never cross JNI. Scratch slots become indices into the
//! same hydrated snapshot; no callback runs while the JVM array is borrowed.
use core::ptr::null_mut;
use jni_sys::{jboolean, jint, jintArray, jlong, jobject, JNIEnv, JNI_ABORT};
use mail_backend::launch::{mail_home_pane_v1, mail_startup_plan_v1};

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_LaunchBackend_startup(
    env: *mut JNIEnv,
    _owner: jobject,
    slots: jintArray,
) -> jlong {
    if slots.is_null() { return -1; }
    let jni = unsafe { crate::buffers::env_table(env) };
    let len = unsafe { jni.GetArrayLength.unwrap()(env, slots) };
    // GetIntArrayElements need not yield a usable pointer for an empty array.
    if len == 0 { return unsafe { mail_startup_plan_v1(null_mut(), 0) }; }
    let data = unsafe { jni.GetIntArrayElements.unwrap()(env, slots, null_mut()) };
    if data.is_null() { return -1; }
    // A fresh private int[] supplies exactly len initialized entries.
    let plan = unsafe { mail_startup_plan_v1(data, len as u32) };
    let mode = if plan < 0 { JNI_ABORT } else { 0 };
    unsafe { jni.ReleaseIntArrayElements.unwrap()(env, slots, data, mode) };
    plan
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_LaunchBackend_pane(
    _env: *mut JNIEnv,
    _owner: jobject,
    saved_list: jboolean,
    restoring: jboolean,
    reader: jboolean,
    reference: jboolean,
    split: jboolean,
) -> jint {
    mail_home_pane_v1(saved_list, restoring, reader, reference, split)
}

fn pane(code: jint) -> Option<mail_backend::launch::Pane> {
    use mail_backend::launch::Pane;
    Some(match code { 0 => Pane::List, 1 => Pane::Reader, 2 => Pane::Split, _ => return None })
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_LaunchBackend_homeKey(
    _: *mut JNIEnv, _: jobject, mode: jint, reader: jboolean, physical: jint, scalar: jint,
) -> jint {
    use mail_backend::launch::input::{shortcut, Action, Key};
    let Some(pane) = pane(mode) else { return Action::Pass as jint };
    let key = match physical {
        1 => Key::Delete,
        2 => Key::Left,
        3 => Key::Right,
        0 => match char::from_u32(scalar as u32) {
            Some(ch) => Key::Text(ch),
            None => return Action::Pass as jint,
        },
        _ => return Action::Pass as jint,
    };
    shortcut(pane, reader != 0, key) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_LaunchBackend_homeRoute(
    _: *mut JNIEnv, _: jobject, toolbar: jboolean, mode: jint, reader: jboolean, only: jboolean,
    drawer: jboolean, open: jboolean, search: jboolean, nested: jboolean, account: jboolean, inbox: jboolean,
) -> jint {
    use mail_backend::launch::input::{Navigation, Route};
    let Some(pane) = pane(mode) else { return Route::System as jint };
    Navigation {
        pane, reader: reader != 0, reader_only: only != 0, drawer: drawer != 0, open: open != 0,
        search: search != 0, nested: nested != 0, account: account != 0, inbox: inbox != 0,
    }.route(toolbar != 0) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_LaunchBackend_entry(
    _env: *mut JNIEnv,
    _owner: jobject,
    shortcut: jboolean,
    requested: jboolean,
    known: jboolean,
    unified: jboolean,
    inbox: jboolean,
    query: jboolean,
    message: jboolean,
    saved: jboolean,
) -> jint {
    mail_backend::launch::mail_home_entry_v1(
        shortcut, requested, known, unified, inbox, query, message, saved,
    )
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_LaunchBackend_account(
    _env: *mut JNIEnv,
    _owner: jobject,
    explicit: jboolean,
    active: jboolean,
    unified: jboolean,
) -> jint {
    mail_backend::launch::home_account(explicit != 0, active != 0, unified != 0) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_LaunchBackend_pollingV1(
    _env: *mut JNIEnv,
    _owner: jobject,
    retry: jboolean,
    pending: jboolean,
) -> jint {
    mail_backend::account_state::polling::plan_v1(retry != 0, pending != 0)
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_backend_LaunchBackend_periodicDelayV1(
    _env: *mut JNIEnv,
    _owner: jobject,
    minutes: jint,
    last: jlong,
    now: jlong,
) -> jlong {
    mail_backend::account_state::polling::periodic_delay(minutes, last, now).unwrap_or(-1)
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_LaunchBackend_syncRulesV2(
    env: *mut JNIEnv, _owner: jobject,
) -> jni_sys::jbyteArray {
    use mail_backend::account_state::sync::{PERIODIC_LOGS, PLAN};
    unsafe {
        let jni = crate::buffers::env_table(env);
        let prefix = PLAN.len() as i32;
        let tail = PERIODIC_LOGS.len() as i32;
        let bytes = jni.NewByteArray.unwrap()(env, prefix + tail);
        if !bytes.is_null() {
            jni.SetByteArrayRegion.unwrap()(env, bytes, 0, prefix, PLAN.as_ptr().cast());
            if !crate::buffers::exception_pending(env) {
                jni.SetByteArrayRegion.unwrap()(env, bytes, prefix, tail, PERIODIC_LOGS.as_ptr().cast());
            }
        }
        bytes
    }
}

#[no_mangle]
pub unsafe extern "system" fn Java_app_smallthings_email_backend_LaunchBackend_syncCompleteV1(
    env: *mut JNIEnv, _owner: jobject, progress: jintArray, slot: jint, success: jboolean,
) -> jint {
    unsafe {
        if progress.is_null() || slot < 0 { return -1; }
        let jni = crate::buffers::env_table(env);
        let len = jni.GetArrayLength.unwrap()(env, progress);
        if len < 3 { return -1; }
        let ptr = jni.GetIntArrayElements.unwrap()(env, progress, null_mut());
        if ptr.is_null() { return -1; }
        let result = mail_backend::account_state::sync::complete(
            core::slice::from_raw_parts_mut(ptr, len as usize), slot as usize, success != 0,
        );
        jni.ReleaseIntArrayElements.unwrap()(env, progress, ptr, 0);
        result
    }
}
