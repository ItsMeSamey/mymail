use crate::arrays::sized;
use jni_sys::*;
use smallthingz_native_ui::settings_slider::*;

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_SettingsIntegerSlider_openNative(
    _: *mut JNIEnv, _: jobject, min: jint, max: jint, value: jint,
) -> jint {
    stui_settings_slider_open(min, max, value) as jint
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_SettingsIntegerSlider_closeNative(
    _: *mut JNIEnv, _: jobject, owner: jint,
) {
    stui_settings_slider_close(owner as u32);
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_SettingsIntegerSlider_placeNative(
    env: *mut JNIEnv, _: jobject, owner: jint, value: jint, enabled: jboolean, w: jint,
    h: jint, density: jfloat, rtl: jboolean, output: jintArray,
) -> jboolean {
    if !sized(env, output, 9) { return JNI_FALSE; }
    let mut frame = [0; 9];
    if !stui_settings_slider_place(owner as u32, value, enabled != 0, w, h, density, rtl != 0, &mut frame) {
        return JNI_FALSE;
    }
    (**env).SetIntArrayRegion.unwrap()(env, output, 0, 9, frame.as_ptr());
    ((**env).ExceptionCheck.unwrap()(env) == 0) as jboolean
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_SettingsIntegerSlider_eventNative(
    env: *mut JNIEnv, _: jobject, owner: jint, kind: jint, arg: jfloat, output: jintArray,
) -> jint {
    if !sized(env, output, 1) { return 0; }
    let mut value = 0;
    let effect = stui_settings_slider_event(owner as u32, kind, arg, &mut value);
    if effect == 2 { (**env).SetIntArrayRegion.unwrap()(env, output, 0, 1, &value); }
    if (**env).ExceptionCheck.unwrap()(env) != 0 { 0 } else { effect }
}
