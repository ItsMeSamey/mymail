//! Bounded JVM string adapter shared by document layout and the app's preview path.
use crate::android_reader_contrast::canvas::{reader_canvas, CANVAS_PREFIX_LIMIT};
use crate::jni_sys::{jint, jstring, jvalue, JNIEnv};

/// # Safety
/// A current JNI environment and a String local to this call (or null).
pub(crate) unsafe fn canvas(env: *mut JNIEnv, html: jstring) -> jint {
    let j = unsafe { &**env };
    let mut text = [0; CANVAS_PREFIX_LIMIT];
    // SAFETY: the VM supplies the function table, the region cannot exceed
    // either buffer and the sole temporary class reference is released below.
    unsafe {
        if html.is_null() {
            let class = j.FindClass.unwrap()(env, c"java/lang/NullPointerException".as_ptr());
            if !class.is_null() {
                j.ThrowNew.unwrap()(env, class, c"html".as_ptr());
                j.DeleteLocalRef.unwrap()(env, class);
            }
            return 0;
        }
        let length = (j.GetStringLength.unwrap()(env, html) as usize).min(text.len());
        j.GetStringRegion.unwrap()(env, html, 0, length as jint, text.as_mut_ptr());
        if j.ExceptionCheck.unwrap()(env) != 0 { return 0; }
        reader_canvas(&text[..length], |unit| {
            // Character.digit retains the platform Unicode version for non-ASCII digits.
            let class = j.FindClass.unwrap()(env, c"java/lang/Character".as_ptr());
            if class.is_null() { return None; }
            let id = j.GetStaticMethodID.unwrap()(env, class, c"digit".as_ptr(), c"(CI)I".as_ptr());
            let digit = if id.is_null() { None } else {
                let args = [jvalue { c: unit }, jvalue { i: 16 }];
                let result = j.CallStaticIntMethodA.unwrap()(env, class, id, args.as_ptr());
                if j.ExceptionCheck.unwrap()(env) != 0 { None } else { u32::try_from(result).ok() }
            };
            j.DeleteLocalRef.unwrap()(env, class);
            digit
        }) as jint
    }
}
