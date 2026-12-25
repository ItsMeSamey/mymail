use crate::android_reader_contrast as paint;
use jni_sys::{jclass, jint, JNIEnv};

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_view_ReaderTextContrast_over(
    _: *mut JNIEnv, _: jclass, color: jint, backing: jint,
) -> jint {
    paint::over(color as u32, backing as u32) as jint
}

#[no_mangle]
pub extern "system" fn Java_app_smallthings_email_legacy_view_ReaderTextContrast_foreground(
    _: *mut JNIEnv, _: jclass, ink: jint, backing: jint,
) -> jint {
    paint::foreground(ink as u32, backing as u32) as jint
}

mod projection;
pub(crate) use projection::Node;
