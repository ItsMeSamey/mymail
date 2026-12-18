use crate::arrays::Ints;
use jni_sys::*;
use smallthingz_native_ui::{abi::stui_v1_grain_strip, surface::*, text_metrics::stui_v1_text_metrics};

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeSurfaceMaterial_colorNative(
    _: *mut JNIEnv, _: jclass, dark: jboolean, role: jint,
) -> jint {
    stui_v1_inspection_color(u32::from(dark == JNI_TRUE), role as u32) as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_ui_NativeSurfaceMaterial_grainNative(
    env: *mut JNIEnv, _: jclass, seed: jint, pixels: jintArray,
) -> jint {
    let Some(mut strip) = Ints::borrow(env, pixels) else { return seed };
    let next = stui_v1_grain_strip(seed as u32, strip.ptr.cast(), strip.len as usize);
    strip.commit();
    next as jint
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeSurfaceMaterial_pageInk(
    _: *mut JNIEnv, _: jclass, background: jint, alpha: jint, preferred: jint,
) -> jlong {
    stui_v1_reader_page_ink(background as u32, alpha as u8, preferred as u32) as jlong
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_ui_NativeSurfaceMaterial_textMetricsNative(
    _: *mut JNIEnv, _: jclass, density: jfloat, scale: jfloat, font: jfloat, height: jfloat,
) -> jlong {
    stui_v1_text_metrics(density, scale, font, height) as jlong
}
