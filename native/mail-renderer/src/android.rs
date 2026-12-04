use std::panic::{AssertUnwindSafe, catch_unwind};
use std::ptr::null_mut;

use jni::JNIEnv;
use jni::objects::{JByteArray, JClass};
use jni::sys::{jboolean, jbyteArray, jfloat};
use style::device::servo::MailFonts;

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_nativeRender(
    mut env: JNIEnv,
    class: JClass,
    dom: JByteArray,
    width: jfloat,
    height: jfloat,
    density: jfloat,
    dark: jboolean,
) -> jbyteArray {
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<jbyteArray, &'static str> {
        let dom = env
            .convert_byte_array(&dom)
            .map_err(|_| "Invalid message DOM")?;
        let font_metrics = MailFonts::android(&mut env, class)?;
        let view =
            crate::render_with_font_metrics(&dom, width, height, density, dark != 0, font_metrics)?;
        env.byte_array_from_slice(&view)
            .map(JByteArray::into_raw)
            .map_err(|_| "Unable to allocate view description")
    }));
    let message = match result {
        Ok(Ok(output)) => return output,
        Ok(Err(message)) => message,
        Err(_) => "HTML or CSS processing failed",
    };
    if matches!(env.exception_check(), Ok(false)) {
        let _ = env.throw_new("java/lang/IllegalArgumentException", message);
    }
    null_mut()
}
