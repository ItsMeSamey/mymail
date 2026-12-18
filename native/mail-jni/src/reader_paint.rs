use crate::android_reader_contrast as paint;
use jni_sys::{jclass, jint, jstring, JNIEnv};

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_blitz_ReaderTextContrast_over(
    _: *mut JNIEnv, _: jclass, color: jint, backing: jint,
) -> jint {
    paint::over(color as u32, backing as u32) as jint
}

#[no_mangle]
pub extern "system" fn Java_org_smallthingz_blitz_ReaderTextContrast_foreground(
    _: *mut JNIEnv, _: jclass, ink: jint, backing: jint,
) -> jint {
    paint::foreground(ink as u32, backing as u32) as jint
}

#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_blitz_ReaderTextContrast_readerCanvas(
    env: *mut JNIEnv, _: jclass, html: jstring,
) -> jint {
    unsafe { crate::android_canvas::canvas(env, html) }
}

// Color modes return unsigned RGB/ARGB in the low word. For shorthands the
// upper word also contains the token's UTF-16 start/length and variable bit.
#[no_mangle]
pub unsafe extern "system" fn Java_org_smallthingz_blitz_ReaderTextContrast_paint(
    env: *mut JNIEnv, _: jclass, input: jstring, mode: jint,
) -> jni_sys::jlong {
    use mail_backend::reader_css::paint::{literal, shorthand, Paint};
    if input.is_null() { return -1; }
    let j = &**env;
    let length = j.GetStringLength.unwrap()(env, input);
    if !(1..=4096).contains(&length) || (mode != 2 && length > 128) { return -1; }
    let mut local = [0u16; 128];
    let ptr = if length as usize <= local.len() {
        j.GetStringRegion.unwrap()(env, input, 0, length, local.as_mut_ptr());
        if j.ExceptionCheck.unwrap()(env) != 0 { return -1; }
        local.as_ptr()
    } else {
        let ptr = j.GetStringChars.unwrap()(env, input, std::ptr::null_mut());
        if ptr.is_null() { return -1; }
        ptr
    };
    let text = std::slice::from_raw_parts(ptr, length as usize);
    let result = match mode {
        0 | 1 => literal(text, mode == 1).map_or(-1, i64::from),
        2 | 3 => match shorthand(text, mode == 3) {
            None => -1,
            Some(Paint::Image) => -2,
            Some(Paint::Variable { start, len }) => (1 << 48) | ((start as i64) << 40) | ((len as i64) << 32),
            Some(Paint::Solid { start, len, argb }) => ((start as i64) << 40) | ((len as i64) << 32) | i64::from(argb),
        },
        _ => -1,
    };
    if length as usize > local.len() { j.ReleaseStringChars.unwrap()(env, input, ptr); }
    result
}

mod projection;
pub(crate) use projection::Node;
