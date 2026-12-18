use crate::arrays::{frame, Longs};
use jni_sys::*;
use smallthingz_native_ui::mail::settings_home::*;
use std::ptr::null_mut;

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_SettingsHome_projectNative(
    env: *mut JNIEnv, _: jclass, debug: jboolean, accounts: jlongArray, previous: jlongArray,
) -> jlongArray {
    if accounts.is_null() { return null_mut(); }
    let Some(ids) = Longs::borrow(env, accounts) else { return null_mut() };
    if ids.len % 2 != 0 { return null_mut(); }
    let n = stui_mail_settings_home_v1_words(debug != 0, ids.len / 2);
    let Some(old) = Longs::borrow(env, previous) else { return null_mut() };
    frame(env, n, |out| stui_mail_settings_home_v1_project(
        debug != 0, ids.ptr, ids.len / 2, old.ptr, old.len, out, n,
    ))
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_SettingsHome_moveNative(
    env: *mut JNIEnv, _: jclass, data: jlongArray, from: jint, to: jint, high: jlong, low: jlong,
) -> jboolean {
    let Some(mut rows) = Longs::borrow(env, data) else { return JNI_FALSE };
    let ok = stui_mail_settings_home_v1_move(rows.ptr, rows.len, from, to, high, low);
    if ok { rows.commit(); }
    ok as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_SettingsHome_destinationNative(
    env: *mut JNIEnv, _: jclass, data: jlongArray, position: jint, high: jlong, low: jlong, delta: jint,
) -> jint {
    let Some(rows) = Longs::borrow(env, data) else { return -1 };
    stui_mail_settings_home_v1_destination(rows.ptr, rows.len, position, high, low, delta)
}
