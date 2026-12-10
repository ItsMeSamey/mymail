//! Document-wide image admission and sampling. Android owns bitmap decoding.
use std::panic::{AssertUnwindSafe, catch_unwind};

use jni::JNIEnv;
use jni::errors::{Error, Result};
use jni::objects::{JByteArray, JClass, JIntArray, JObject, JObjectArray, JValue};
use jni::sys::{jboolean, jint, jintArray};

const MAX_IMAGE_BYTES: i32 = 8 * 1024 * 1024;
const MAX_IMAGE_PIXELS: i64 = 4 * 1024 * 1024;
const ELEMENT: &str = "org/smallthingz/blitz/ViewTree$Element";
const PICTURE: &str = "org/smallthingz/blitz/MailImageBatch$Picture";
const FACTORY: &str = "android/graphics/BitmapFactory";
const OPTIONS: &str = "android/graphics/BitmapFactory$Options";
const DECODE_SIG: &str = "([BIILandroid/graphics/BitmapFactory$Options;)Landroid/graphics/Bitmap;";

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MailImageBatch_initNative(
    mut env: JNIEnv,
    _: JClass,
    doc: JObject,
    density: f32,
    fit: jboolean,
) -> jintArray {
    let result = catch_unwind(AssertUnwindSafe(|| init(&mut env, &doc, density, fit != 0)));
    finish(&mut env, result).unwrap_or(std::ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MailImageBatch_canDecode(
    mut env: JNIEnv,
    batch: JObject,
    id: jint,
) -> jboolean {
    let result = catch_unwind(AssertUnwindSafe(|| {
        decode_target(&mut env, &batch, id).map(|target| target.is_some())
    }));
    u8::from(finish(&mut env, result).unwrap_or(false))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_MailImageBatch_decodeNative(
    mut env: JNIEnv,
    batch: JObject,
    id: jint,
    bytes: JByteArray,
    length: jint,
) -> jboolean {
    let result = catch_unwind(AssertUnwindSafe(|| decode(&mut env, &batch, id, &bytes, length)));
    u8::from(finish(&mut env, result).unwrap_or(false))
}

fn finish<T>(env: &mut JNIEnv, result: std::thread::Result<Result<T>>) -> Option<T> {
    match result {
        Ok(Ok(value)) => Some(value),
        Ok(Err(_)) | Err(_) => {
            if matches!(env.exception_check(), Ok(false)) {
                let _ = env.throw_new("java/lang/IllegalStateException", "Mail image batch failed");
            }
            None
        }
    }
}

// Java Math.round(float), including saturation and NaN -> 0.
fn round_px(value: f32) -> i32 {
    (f64::from(value) + 0.5).floor() as i32
}

fn init(env: &mut JNIEnv, doc: &JObject, density: f32, fit: bool) -> Result<jintArray> {
    let images = JObjectArray::from(env.get_field(doc, "images", "[Ljava/lang/String;")?.l()?);
    let count = env.get_array_length(&images)?;
    let mut widths = vec![0; count as usize];
    if count > 1 {
        let body = env.get_field(doc, "body", "Lorg/smallthingz/blitz/ViewTree$Element;")?.l()?;
        if !body.is_null() {
            let mut viewport = env.get_field(doc, "widthPx", "I")?.i()?;
            if !fit {
                let fixed = env.get_field(doc, "fixedWidthCss", "F")?.f()?;
                viewport = viewport.max(round_px(fixed * density).min(65535));
            }
            let element_class = env.find_class(ELEMENT)?;
            collect_widths(env, &body, &element_class, viewport.max(1), density, &mut widths)?;
        }
    }
    let array = env.new_int_array(count)?;
    env.set_int_array_region(&array, 0, &widths)?;
    Ok(array.into_raw())
}

fn collect_widths(
    env: &mut JNIEnv,
    node: &JObject,
    element_class: &JClass,
    viewport: i32,
    density: f32,
    widths: &mut [i32],
) -> Result<()> {
    let id = env.get_field(node, "image", "C")?.c()? as usize;
    if id != 0 {
        let style = env.get_field(node, "style", "Lorg/smallthingz/blitz/ViewTree$Style;")?.l()?;
        let css = env.get_field(&style, "width", "F")?.f()?;
        if css != 0.0 && env.get_field(&style, "height", "F")?.f()? != 0.0 {
            let width = if css > 0.0 && css.is_finite() {
                viewport.min(round_px(css * density).max(1))
            } else {
                viewport
            };
            let Some(target) = widths.get_mut(id) else {
                env.throw_new("java/lang/ArrayIndexOutOfBoundsException", id.to_string())?;
                return Err(Error::JavaException);
            };
            *target = (*target).max(width);
        }
    }
    let children = JObjectArray::from(env.get_field(node, "children", "[Ljava/lang/Object;")?.l()?);
    for index in 0..env.get_array_length(&children)? {
        // One frame per recursive level, not per document node.
        env.with_local_frame(16, |env| {
            let child = env.get_object_array_element(&children, index)?;
            if !child.is_null() && env.is_instance_of(&child, element_class)? {
                collect_widths(env, &child, element_class, viewport, density, widths)?;
            }
            Ok::<(), Error>(())
        })?;
    }
    Ok(())
}

fn decode_target(env: &mut JNIEnv, batch: &JObject, id: jint) -> Result<Option<(i64, i64)>> {
    let widths = JIntArray::from(env.get_field(batch, "targetWidths", "[I")?.l()?);
    let mut target = [0];
    env.get_int_array_region(&widths, id, &mut target)?;
    if target[0] == 0 {
        return Ok(None);
    }
    let remaining = env.get_field(batch, "remaining", "J")?.j()?;
    Ok((remaining != 0).then_some((i64::from(target[0]), remaining)))
}

fn interrupted(env: &mut JNIEnv, thread: &JObject) -> Result<bool> {
    env.call_method(thread, "isInterrupted", "()Z", &[])?.z()
}

fn decode(
    env: &mut JNIEnv,
    batch: &JObject,
    id: jint,
    bytes: &JByteArray,
    length: jint,
) -> Result<bool> {
    let Some((target, remaining)) = decode_target(env, batch, id)? else {
        return Ok(false);
    };
    if bytes.is_null()
        || length <= 0
        || length > MAX_IMAGE_BYTES
        || length > env.get_array_length(bytes)?
    {
        return Ok(false);
    }
    let thread = env.call_static_method("java/lang/Thread", "currentThread", "()Ljava/lang/Thread;", &[])?.l()?;
    if interrupted(env, &thread)? {
        return Ok(false);
    }
    let looper = env.find_class("android/os/Looper")?;
    let caller = env.call_static_method(&looper, "myLooper", "()Landroid/os/Looper;", &[])?.l()?;
    let main = env.call_static_method(&looper, "getMainLooper", "()Landroid/os/Looper;", &[])?.l()?;
    if env.is_same_object(&caller, &main)? {
        env.throw_new("java/lang/IllegalStateException", "Mail image decoding requires a worker thread")?;
        return Err(Error::JavaException);
    }

    let options = env.new_object(OPTIONS, "()V", &[])?;
    env.set_field(&options, "inJustDecodeBounds", "Z", JValue::Bool(1))?;
    let factory = env.find_class(FACTORY)?;
    let args = [
        JValue::Object(bytes.as_ref()),
        JValue::Int(0),
        JValue::Int(length),
        JValue::Object(&options),
    ];
    env.call_static_method(&factory, "decodeByteArray", DECODE_SIG, &args)?;
    let width = env.get_field(&options, "outWidth", "I")?.i()?;
    let height = env.get_field(&options, "outHeight", "I")?.i()?;
    if width <= 0 || height <= 0 {
        return Ok(false);
    }
    let cap = MAX_IMAGE_PIXELS.min(remaining);
    let (w, h) = (i64::from(width), i64::from(height));
    let mut sample = 1_i64;
    while ((w + sample - 1) / sample) * ((h + sample - 1) / sample) > cap
        || w / (2 * sample) >= target
    {
        if sample >= 1 << 30 {
            return Ok(false);
        }
        sample *= 2;
    }
    env.set_field(&options, "inJustDecodeBounds", "Z", JValue::Bool(0))?;
    env.set_field(&options, "inSampleSize", "I", JValue::Int(sample as i32))?;
    let bitmap = env.call_static_method(&factory, "decodeByteArray", DECODE_SIG, &args)?.l()?;
    if bitmap.is_null() {
        return Ok(false);
    }
    let pixels = i64::from(env.call_method(&bitmap, "getWidth", "()I", &[])?.i()?)
        * i64::from(env.call_method(&bitmap, "getHeight", "()I", &[])?.i()?);
    if pixels > remaining || interrupted(env, &thread)? {
        env.call_method(&bitmap, "recycle", "()V", &[])?;
        return Ok(false);
    }
    let picture = env.new_object(
        PICTURE,
        "(Landroid/graphics/Bitmap;II)V",
        &[JValue::Object(&bitmap), JValue::Int(width), JValue::Int(height)],
    )?;
    let pictures = JObjectArray::from(
        env.get_field(batch, "pictures", "[Lorg/smallthingz/blitz/MailImageBatch$Picture;")?
            .l()?,
    );
    env.set_object_array_element(&pictures, id, &picture)?;
    env.set_field(batch, "remaining", "J", JValue::Long(remaining - pixels))?;
    Ok(true)
}
