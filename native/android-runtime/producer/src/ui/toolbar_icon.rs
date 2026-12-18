use crate::arrays::{raise, sized};
use jni_sys::*;
use smallthingz_native_ui::toolbar_icon::stui_toolbar_icon_frame;

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_ToolbarIconAction_frameNative(
    env: *mut JNIEnv, _: jobject, width: jint, height: jint, density: jfloat, output: jintArray,
) {
    let mut frame = [0; 7];
    if !sized(env, output, 7) || !stui_toolbar_icon_frame(width as u32, height as u32, density, frame.as_mut_ptr()) {
        raise(env, c"java/lang/IllegalArgumentException", c"Invalid toolbar icon frame");
        return;
    }
    (**env).SetIntArrayRegion.unwrap()(env, output, 0, 7, frame.as_ptr());
}
