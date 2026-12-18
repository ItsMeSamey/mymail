//! Synchronous JNI UTF-16 conversions. No JVM pointer may outlive its callback.
use crate::buffers::{env_table, throw_new};
use jni_sys::{jsize, jstring, JNIEnv};
use std::ptr::null_mut;

pub(crate) unsafe fn read(env: *mut JNIEnv, input: jstring) -> Option<String> {
    with_units(env, input, |units| Some(String::from_utf16_lossy(units)))
}

pub(crate) unsafe fn with_units<T>(
    env: *mut JNIEnv, input: jstring, f: impl FnOnce(&[u16]) -> Option<T>,
) -> Option<T> {
    if input.is_null() {
        throw_new(env, c"java/lang/NullPointerException", c"Missing text");
        return None;
    }
    let jni = env_table(env);
    let length = jni.GetStringLength.unwrap()(env, input) as usize;
    if length == 0 { return f(&[]); }
    if length > isize::MAX as usize / 2 { return None; }
    let chars = jni.GetStringChars.unwrap()(env, input, null_mut());
    if chars.is_null() { return None; }
    // Preserve embedded NULs and supplementary characters; malformed surrogates
    // use the same replacement character as HTML5 input decoding.
    let result = f(std::slice::from_raw_parts(chars, length));
    jni.ReleaseStringChars.unwrap()(env, input, chars);
    result
}

pub(crate) unsafe fn write(env: *mut JNIEnv, output: impl AsRef<str>) -> Option<jstring> {
    let count = jsize::try_from(output.as_ref().encode_utf16().count()).ok()?;
    let mut units = Vec::new();
    units.try_reserve_exact(count as usize).ok()?;
    units.extend(output.as_ref().encode_utf16());
    drop(output);
    let result = env_table(env).NewString.unwrap()(env, units.as_ptr(), count);
    (!result.is_null()).then_some(result)
}

#[cfg(feature = "compose-quote")]
pub(crate) unsafe fn fields<const N: usize>(
    env: *mut JNIEnv, fields: [Option<&str>; N],
) -> Option<jni_sys::jobjectArray> {
    let jni = env_table(env);
    let class = jni.FindClass.unwrap()(env, c"java/lang/String".as_ptr());
    if class.is_null() { return None; }
    let result = jni.NewObjectArray.unwrap()(env, N as jsize, class, null_mut());
    jni.DeleteLocalRef.unwrap()(env, class);
    if result.is_null() { return None; }
    for (i, field) in fields.into_iter().enumerate() {
        if let Some(value) = field {
            let text = write(env, value)?;
            jni.SetObjectArrayElement.unwrap()(env, result, i as jsize, text);
            jni.DeleteLocalRef.unwrap()(env, text);
            if crate::buffers::exception_pending(env) { return None; }
        }
    }
    Some(result)
}

pub(crate) unsafe fn finish(env: *mut JNIEnv, result: Option<jstring>) -> jstring {
    result.unwrap_or_else(|| {
        // Do not clear an existing VM exception.
        throw_new(env, c"java/lang/OutOfMemoryError", c"Cannot allocate JVM text");
        null_mut()
    })
}
