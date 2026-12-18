//! The pinned component exposes its synchronized Android pane owner through
//! an opaque C ABI. The Android view exclusively owns and closes its handle.
use jni_sys::*;
use std::ffi::c_void;

type Panes = *mut c_void;
extern "C" {
    fn stui_mail_panes_create() -> Panes;
    fn stui_mail_panes_drop(pane: Panes);
    fn stui_mail_panes_split(w: i32, h: i32, density: f32, font: f32, landscape: bool) -> bool;
    fn stui_mail_panes_layout(pane: Panes, w: i32, h: i32, density: f32, font: f32,
        rtl: bool, reader: bool, landscape: bool, rail: bool, out: *mut [i32; 10]) -> bool;
    fn stui_mail_panes_hit(pane: Panes, x: i32, y: i32, touch: bool) -> i32;
    fn stui_mail_panes_gesture(pane: Panes, op: i32, side: i32, x: i32);
    fn stui_mail_panes_restore(pane: Panes, folders: f32, feed: f32);
    fn stui_mail_panes_saved(pane: Panes, out: *mut [f32; 2]);
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_MailAdaptivePanes_createNative(
    _: *mut JNIEnv, _: jclass,
) -> jlong {
    stui_mail_panes_create() as usize as jlong
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_MailAdaptivePanes_closeNative(
    _: *mut JNIEnv, _: jclass, h: jlong,
) {
    stui_mail_panes_drop(h as usize as Panes);
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_MailAdaptivePanes_splitNative(
    _: *mut JNIEnv, _: jclass, w: jint, h: jint, density: jfloat, font: jfloat, landscape: jboolean,
) -> jboolean {
    stui_mail_panes_split(w, h, density, font, landscape != 0) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_MailAdaptivePanes_layoutNative(
    env: *mut JNIEnv, _: jclass, handle: jlong, w: jint, h: jint, density: jfloat, font: jfloat,
    rtl: jboolean, reader: jboolean, landscape: jboolean, rail: jboolean, out: jintArray,
) -> jboolean {
    let j = &**env;
    if handle == 0 || out.is_null() || j.GetArrayLength.unwrap()(env, out) < 10 { return JNI_FALSE; }
    let mut pairs = [0; 10];
    let split = stui_mail_panes_layout(handle as usize as Panes, w, h, density, font,
        rtl != 0, reader != 0, landscape != 0, rail != 0, &mut pairs);
    j.SetIntArrayRegion.unwrap()(env, out, 0, 10, pairs.as_ptr());
    split as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_MailAdaptivePanes_hitNative(
    _: *mut JNIEnv, _: jclass, handle: jlong, x: jint, y: jint, touch: jboolean,
) -> jint {
    if handle == 0 { return -1; }
    stui_mail_panes_hit(handle as usize as Panes, x, y, touch != 0)
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_MailAdaptivePanes_gestureNative(
    _: *mut JNIEnv, _: jclass, handle: jlong, op: jint, side: jint, x: jint,
) {
    if handle != 0 { stui_mail_panes_gesture(handle as usize as Panes, op, side, x); }
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_MailAdaptivePanes_restoreNative(
    _: *mut JNIEnv, _: jclass, handle: jlong, folders: jfloat, feed: jfloat,
) {
    if handle != 0 { stui_mail_panes_restore(handle as usize as Panes, folders, feed); }
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_MailAdaptivePanes_savedNative(
    env: *mut JNIEnv, _: jclass, handle: jlong, out: jfloatArray,
) {
    let j = &**env;
    if handle == 0 || out.is_null() || j.GetArrayLength.unwrap()(env, out) < 2 { return; }
    let mut pair = [0.; 2];
    stui_mail_panes_saved(handle as usize as Panes, &mut pair);
    j.SetFloatArrayRegion.unwrap()(env, out, 0, 2, pair.as_ptr());
}
