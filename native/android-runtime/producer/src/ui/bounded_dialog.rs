use crate::arrays::{sized, Callback};
use jni_sys::*;
use smallthingz_native_ui::bounded_dialog::*;

extern "C" fn measure(context: u64, index: i32, w: i32, h: i32) -> u64 {
    unsafe { (&*(context as usize as *const Callback)).measure(index, w, h).unwrap_or(u64::MAX) }
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_NativeBoundedDialog_measureNative(
    env: *mut JNIEnv, panel: jobject, width: jint, budget: jint, inset: jint, header: jboolean,
    body_min: jint, footer_min: jint, bounds: jintArray,
) -> jint {
    if !sized(env, bounds, 12) { return -1; }
    let Some(mut host) = Callback::lookup(env, panel, c"measureSlot", c"(III)J") else { return -1 };
    let layout = stui_v1_bounded_dialog(width, budget, inset, i32::from(header == JNI_TRUE), body_min, footer_min,
        host.context() as usize as u64, Some(measure));
    let j = &**env;
    if j.ExceptionCheck.unwrap()(env) != 0 || layout.status != 0 { return -1; }
    j.SetIntArrayRegion.unwrap()(env, bounds, 0, 12, layout.bounds.as_ptr().cast());
    layout.height
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeBoundedDialog_dragDismissNative(
    _: *mut JNIEnv, _: jobject, distance: jfloat, velocity: jfloat, density: jfloat,
) -> jboolean {
    (stui_v1_sheet_drag_dismiss(distance, velocity, density) != 0) as jboolean
}
