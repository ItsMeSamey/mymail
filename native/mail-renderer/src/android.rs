use std::panic::{AssertUnwindSafe, catch_unwind};
use std::ptr::null_mut;

use jni::JNIEnv;
use jni::objects::{JByteArray, JClass, JObject, JValue};
use jni::sys::{jboolean, jbyteArray, jfloat, jobject};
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
    finish(&mut env, result)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_nativeRenderHtml(
    mut env: JNIEnv,
    class: JClass,
    html: JByteArray,
    width: jfloat,
    height: jfloat,
    density: jfloat,
    dark: jboolean,
) -> jobject {
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<jobject, &'static str> {
        let source = env
            .convert_byte_array(&html)
            .map_err(|_| "Invalid message source")?;
        let font_metrics = MailFonts::android(&mut env, class)?;
        let (tree, flow) = match crate::render_html_with_font_metrics(
            &source,
            width,
            height,
            density,
            dark != 0,
            font_metrics,
        ) {
            Ok(resolved) => resolved,
            Err(crate::HtmlRenderError::UseHost) => return Ok(null_mut()),
            Err(crate::HtmlRenderError::Render(message)) => return Err(message),
        };
        let bytes = env
            .byte_array_from_slice(&tree)
            .map_err(|_| "Unable to allocate view description")?;
        let flow = env
            .new_string(flow)
            .map_err(|_| "Unable to allocate paragraph flow")?;
        env.new_object(
            "org/smallthingz/blitz/EmailHtmlView$ResolvedTree",
            "([BLjava/lang/String;)V",
            &[JValue::Object(&bytes), JValue::Object(&flow)],
        )
        .map(JObject::into_raw)
        .map_err(|_| "Unable to allocate layout result")
    }));
    finish(&mut env, result)
}

fn finish(env: &mut JNIEnv, result: std::thread::Result<Result<jobject, &'static str>>) -> jobject {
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
