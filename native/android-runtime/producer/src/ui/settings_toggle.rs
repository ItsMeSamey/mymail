use crate::arrays::{measure_child, sized, Callback};
use jni_sys::*;
use smallthingz_native_ui::settings_toggle::stui_toggle_layout;

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_SettingsToggleRow_layoutNative(
    env: *mut JNIEnv, row: jobject, w: jint, h: jint, density: jfloat, flags: jint,
    assigned_w: jint, assigned_h: jint, out: jintArray,
) {
    if !sized(env, out, 18) { return; }
    let Some(mut host) = Callback::lookup(env, row, c"measureChildSlot", c"(III)J") else { return };
    let mut bounds = [0; 18];
    let ok = stui_toggle_layout(w as u32, h as u32, density, flags as u32, assigned_w, assigned_h,
        host.context(), Some(measure_child), bounds.as_mut_ptr());
    if ok && (**env).ExceptionCheck.unwrap()(env) == 0 {
        (**env).SetIntArrayRegion.unwrap()(env, out, 0, 18, bounds.as_ptr());
    }
}
