use crate::arrays::{measure_child, sized, Callback};
use jni_sys::*;
use smallthingz_native_ui::settings_action::stui_settings_action_layout;

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_SettingsActionRow_layoutNative(
    env: *mut JNIEnv, row: jobject, w: jint, h: jint, density: jfloat, scale: jfloat, icon: jboolean,
    accessory: jboolean, rtl: jboolean, assigned_w: jint, assigned_h: jint, out: jintArray,
) {
    if !sized(env, out, 14) { return; }
    let Some(mut host) = Callback::lookup(env, row, c"measureSlot", c"(III)J") else { return };
    let mut bounds = [0; 14];
    let ok = stui_settings_action_layout(w as u32, h as u32, density, scale, icon != 0, accessory != 0,
        rtl != 0, assigned_w, assigned_h, host.context(), Some(measure_child), bounds.as_mut_ptr());
    if ok && (**env).ExceptionCheck.unwrap()(env) == 0 {
        (**env).SetIntArrayRegion.unwrap()(env, out, 0, 14, bounds.as_ptr());
    }
}
