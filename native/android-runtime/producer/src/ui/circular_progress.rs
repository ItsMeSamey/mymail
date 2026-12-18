use crate::arrays::sized;
use jni_sys::*;
use smallthingz_native_ui::circular_progress::*;

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_CircularProgressView_openNative(
    _: *mut JNIEnv, _: jobject, color: jint,
) -> jlong {
    stui_v1_circular_open(color as u32)
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_CircularProgressView_closeNative(
    _: *mut JNIEnv, _: jobject, id: jlong,
) {
    stui_v1_circular_close(id);
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_CircularProgressView_frameNative(
    env: *mut JNIEnv, _: jobject, id: jlong, w: jint, h: jint, density: jfloat, color: jint, grain: jint,
    active: jboolean, scale: jfloat, now: jlong, tick: jboolean, output: jintArray,
) -> jint {
    if !sized(env, output, 11) { return -1; }
    let frame = stui_v1_circular_frame(id, w, h, density, color as u32, grain, active.into(), scale, now, tick.into());
    if frame.animate >= 0 {
        (**env).SetIntArrayRegion.unwrap()(env, output, 0, 11, frame.words.as_ptr().cast());
    }
    frame.animate
}
