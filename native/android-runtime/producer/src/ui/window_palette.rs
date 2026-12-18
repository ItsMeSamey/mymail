use crate::arrays::{sized, Callback};
use jni_sys::*;
use smallthingz_native_ui::window_palette::stui_v1_window_palette;
use std::ffi::c_void;

unsafe extern "C" fn read_color(context: *mut c_void, resource: u32, argb: *mut u32) -> u32 {
    let host = &*context.cast::<Callback>();
    let j = &**host.env;
    if j.ExceptionCheck.unwrap()(host.env) != 0 { return 0; }
    let args = [jvalue { i: resource as jint }];
    let value = j.CallIntMethodA.unwrap()(host.env, host.view, host.method, args.as_ptr());
    if j.ExceptionCheck.unwrap()(host.env) != 0 { return 0; }
    *argb = value as u32;
    1
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_NativeSemanticPalette_resolveNative(
    env: *mut JNIEnv, _: jclass, context: jobject, sdk: jint, dark: jboolean, output: jintArray,
) -> jboolean {
    if sdk < 0 || !sized(env, output, 50) { return JNI_FALSE; }
    let Some(mut host) = Callback::lookup(env, context, c"getColor", c"(I)I") else { return JNI_FALSE };
    let mut colors = [0; 50];
    let ok = stui_v1_window_palette(sdk as u32, u32::from(dark == JNI_TRUE), host.context(),
        Some(read_color), colors.as_mut_ptr(), colors.len());
    let j = &**env;
    if ok == 0 || j.ExceptionCheck.unwrap()(env) != 0 { return JNI_FALSE; }
    j.SetIntArrayRegion.unwrap()(env, output, 0, 50, colors.as_ptr().cast());
    (j.ExceptionCheck.unwrap()(env) == 0) as jboolean
}
