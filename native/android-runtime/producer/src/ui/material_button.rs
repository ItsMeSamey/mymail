//! The pinned button's input owner exposes only its stable C ABI.
use jni_sys::*;

#[repr(C)]
#[derive(Default)]
struct Frame {
    owner: u32, width: i32, height: i32, left: i32, top: i32, right: i32, bottom: i32, effects: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Default)]
struct Contact { x: f32, y: f32, tool: i32 }

extern "C" {
    fn stui_button_v1_layout(owner: u32, attach: bool, width: i32, height: i32, surface_w: i32, surface_h: i32,
        density: f32, radius: f32, rtl: bool, enabled: bool, frame: *mut Frame) -> bool;
    fn stui_button_v1_event(owner: u32, phase: i32, argument: i32, detail: i32,
        contacts: *const Contact, count: usize, hotspot: *mut [f32; 2]) -> u32;
    fn stui_button_v1_colors(owner: u32, fill: u32, ink: u32, time: i64, scale: f32,
        visible: bool, colors: *mut [u32; 2]) -> bool;
    fn stui_button_v1_close(owner: u32);
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_MaterialButtonNative_layout(
    env: *mut JNIEnv, _: jclass, owner: jint, attach: jboolean, w: jint, h: jint, surface_w: jint, surface_h: jint,
    density: jfloat, radius: jfloat, rtl: jboolean, enabled: jboolean, out: jintArray,
) -> jboolean {
    let j = &**env;
    if out.is_null() || j.GetArrayLength.unwrap()(env, out) < 8 { return JNI_FALSE; }
    let mut f = Frame::default();
    if !stui_button_v1_layout(owner as u32, attach != 0, w, h, surface_w, surface_h, density, radius,
        rtl != 0, enabled != 0, &mut f) { return JNI_FALSE; }
    let words = [f.owner as jint, f.width, f.height, f.left, f.top, f.right, f.bottom, f.effects as jint];
    j.SetIntArrayRegion.unwrap()(env, out, 0, 8, words.as_ptr());
    JNI_TRUE
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_MaterialButtonNative_event(
    env: *mut JNIEnv, _: jclass, id: jint, phase: jint, argument: jint, detail: jint,
    coords: jfloatArray, tools: jintArray, count: jint,
) -> jint {
    if !(0..=32).contains(&count) { return 0; }
    let j = &**env;
    let mut contacts = [Contact::default(); 32];
    if count > 0 {
        if coords.is_null() || tools.is_null() || j.GetArrayLength.unwrap()(env, coords) < 2 * count
            || j.GetArrayLength.unwrap()(env, tools) < count { return 0; }
        let mut xy = [0.; 64];
        let mut kinds = [0; 32];
        j.GetFloatArrayRegion.unwrap()(env, coords, 0, 2 * count, xy.as_mut_ptr());
        j.GetIntArrayRegion.unwrap()(env, tools, 0, count, kinds.as_mut_ptr());
        if j.ExceptionCheck.unwrap()(env) != 0 { return 0; }
        for i in 0..count as usize {
            contacts[i] = Contact { x: xy[2 * i], y: xy[2 * i + 1], tool: kinds[i] };
        }
    }
    let mut hotspot = [0.; 2];
    let flags = stui_button_v1_event(id as u32, phase, argument, detail, contacts.as_ptr(), count as usize, &mut hotspot);
    if flags & 64 != 0 && !coords.is_null() && j.GetArrayLength.unwrap()(env, coords) >= 2 {
        j.SetFloatArrayRegion.unwrap()(env, coords, 0, 2, hotspot.as_ptr());
    }
    flags as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_MaterialButtonNative_close(
    _: *mut JNIEnv, _: jclass, owner: jint,
) {
    stui_button_v1_close(owner as u32);
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_MaterialButtonNative_colors(
    env: *mut JNIEnv, _: jclass, id: jint, fill: jint, ink: jint, time: jlong, scale: jfloat,
    visible: jboolean, output: jintArray,
) -> jboolean {
    let j = &**env;
    if output.is_null() || j.GetArrayLength.unwrap()(env, output) < 2 { return JNI_FALSE; }
    let mut colors = [0; 2];
    let running = stui_button_v1_colors(id as u32, fill as u32, ink as u32, time, scale, visible != 0, &mut colors);
    j.SetIntArrayRegion.unwrap()(env, output, 0, 2, colors.as_ptr().cast());
    running as jboolean
}
