//! Bind decoded pictures to their still-mounted stock TextView spans.

use std::panic::{AssertUnwindSafe, catch_unwind};

use jni::JNIEnv;
use jni::errors::Result;
use jni::objects::{JClass, JObject, JObjectArray, JValue};

const LAYOUT: &str = "Lorg/smallthingz/blitz/EmailHtmlView$AndroidLayout;";
const ELEMENT: &str = "Lorg/smallthingz/blitz/ViewTree$Element;";
const STYLE: &str = "Lorg/smallthingz/blitz/ViewTree$Style;";
const BITMAP_DRAWABLE: &str = "android/graphics/drawable/BitmapDrawable";
const IMAGE_SPAN: &str = "org/smallthingz/blitz/EmailHtmlView$MessageImageSpan";
const FULL_TABLE: &str = "org/smallthingz/blitz/EmailHtmlView$FullWidthTable";
const TABLE: &str = "android/widget/TableLayout";
const VIEW: &str = "android/view/View";
const PARENT: &str = "()Landroid/view/ViewParent;";
const MATCH_PARENT: i32 = -1;
const WRAP_CONTENT: i32 = -2;
const SPAN_EXCLUSIVE_EXCLUSIVE: i32 = 0x21;

fn dimension(css: f32, density: f32, fallback: i32) -> i32 {
    if css == -1.0 {
        return MATCH_PARENT;
    }
    if css.is_nan() {
        return fallback;
    }
    let px = (f64::from(css) * f64::from(density)).clamp(-65535.0, 65535.0);
    ((px + 0.5).floor() as i32).max(0)
}

fn drawable<'local>(
    env: &mut JNIEnv<'local>,
    owner: &JObject,
    node: &JObject,
    picture: &JObject,
    density: f32,
    width_px: i32,
) -> Result<Option<JObject<'local>>> {
    let style = env.get_field(node, "style", STYLE)?.l()?;
    let natural_width = env.get_field(picture, "naturalWidth", "I")?.i()?;
    let css_width = env.get_field(&style, "width", "F")?.f()?;
    let css_height = env.get_field(&style, "height", "F")?.f()?;
    let mut declared_width = dimension(css_width, density, natural_width);
    let declared_height = dimension(css_height, density, WRAP_CONTENT);
    if declared_width == 0 || declared_height == 0 {
        return Ok(None);
    }
    if declared_width == MATCH_PARENT {
        declared_width = width_px;
    }
    let width = declared_width.min(width_px).max(1);
    let height = if declared_height > 0 {
        declared_height
    } else {
        let natural_height = env.get_field(picture, "naturalHeight", "I")?.i()?;
        let scaled = natural_height as f32 * width as f32 / natural_width as f32;
        // Compute Math.round(float) without rounding the halfway addition to f32.
        (((f64::from(scaled) + 0.5).floor()) as i32).max(1)
    };
    let resources = env
        .call_method(owner, "getResources", "()Landroid/content/res/Resources;", &[])?
        .l()?;
    let bitmap = env.get_field(picture, "bitmap", "Landroid/graphics/Bitmap;")?.l()?;
    let drawable = env.new_object(
        BITMAP_DRAWABLE,
        "(Landroid/content/res/Resources;Landroid/graphics/Bitmap;)V",
        &[JValue::Object(&resources), JValue::Object(&bitmap)],
    )?;
    env.call_method(
        &drawable,
        "setBounds",
        "(IIII)V",
        &[JValue::Int(0), JValue::Int(0), JValue::Int(width), JValue::Int(height.min(65535))],
    )?;
    Ok(Some(drawable))
}

fn mark_inline_dirty(env: &mut JNIEnv, view: &JObject) -> Result<()> {
    let mut ancestor = env.call_method(view, "getParent", PARENT, &[])?.l()?;
    // JNI IsInstanceOf(null, class) differs from Java instanceof; guard null explicitly.
    while !ancestor.is_null() && env.is_instance_of(&ancestor, VIEW)?
        && !env.is_instance_of(&ancestor, TABLE)?
    {
        let parent = env.call_method(&ancestor, "getParent", PARENT, &[])?.l()?;
        env.delete_local_ref(ancestor)?;
        ancestor = parent;
    }
    if !ancestor.is_null() && env.is_instance_of(&ancestor, FULL_TABLE)? {
        let leaves = env.get_field(&ancestor, "inlineArtwork", "[Landroid/widget/TextView;")?.l()?;
        if !leaves.is_null() {
            env.set_field(&ancestor, "inlineMetricsDirty", "Z", JValue::Bool(1))?;
        }
    }
    Ok(())
}

fn show_pictures(
    env: &mut JNIEnv,
    owner: &JObject,
    layout: &JObject,
    pictures: &JObjectArray,
) -> Result<()> {
    let pending = env.get_field(layout, "pendingSlots", "Ljava/util/List;")?.l()?;
    let sources = JObjectArray::from(env.get_field(layout, "sources", "[Ljava/lang/String;")?.l()?);
    let density = env.get_field(layout, "density", "F")?.f()?;
    let width_px = env.get_field(layout, "widthPx", "I")?.i()?;
    let mut i = 0;
    let mut waiting = 0;
    while i < env.call_method(&pending, "size", "()I", &[])?.i()? {
        let missing = env.with_local_frame(24, |env| -> Result<bool> {
            let slot = env.call_method(&pending, "get", "(I)Ljava/lang/Object;", &[JValue::Int(i)])?.l()?;
            let node = env.get_field(&slot, "node", ELEMENT)?.l()?;
            let id = i32::from(env.get_field(&node, "image", "C")?.c()?);
            let picture = env.get_object_array_element(pictures, id)?;
            if picture.is_null() {
                env.call_method(&pending, "set", "(ILjava/lang/Object;)Ljava/lang/Object;",
                    &[JValue::Int(waiting), JValue::Object(&slot)])?;
                return Ok(true);
            }
            if let Some(drawable) = drawable(env, owner, &node, &picture, density, width_px)? {
                let view = env.get_field(&slot, "view", "Landroid/widget/TextView;")?.l()?;
                let text = env.call_method(&view, "getText", "()Ljava/lang/CharSequence;", &[])?.l()?;
                let source = env.get_object_array_element(&sources, id)?;
                let image = env.new_object(IMAGE_SPAN,
                    "(Landroid/graphics/drawable/BitmapDrawable;Ljava/lang/String;)V",
                    &[JValue::Object(&drawable), JValue::Object(&source)])?;
                let start = env.get_field(&slot, "start", "I")?.i()?;
                let end = env.get_field(&slot, "end", "I")?.i()?;
                env.call_method(&text, "setSpan", "(Ljava/lang/Object;III)V",
                    &[JValue::Object(&image), JValue::Int(start), JValue::Int(end),
                      JValue::Int(SPAN_EXCLUSIVE_EXCLUSIVE)])?;
                if env.get_field(&node, "inlineTrackSpacing", "B")?.b()? >= 0 {
                    mark_inline_dirty(env, &view)?;
                }
                env.call_method(&view, "setVisibility", "(I)V", &[JValue::Int(0)])?;
                env.call_method(&view, "requestLayout", "()V", &[])?;
                env.call_method(&view, "invalidate", "()V", &[])?;
            }
            Ok(false)
        })?;
        waiting += i32::from(missing);
        i += 1;
    }
    let size = env.call_method(&pending, "size", "()I", &[])?.i()?;
    let processed = env.call_method(
        &pending, "subList", "(II)Ljava/util/List;", &[JValue::Int(waiting), JValue::Int(size)],
    )?.l()?;
    env.call_method(&processed, "clear", "()V", &[])?;
    if waiting == 0 {
        let active = env.get_field(owner, "activeLayout", LAYOUT)?.l()?;
        if env.is_same_object(&active, layout)? {
            env.set_field(owner, "activeLayout", LAYOUT, JValue::Object(&JObject::null()))?;
        }
    }
    Ok(())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_nativeShowPictures<'local>(
    mut env: JNIEnv<'local>,
    _: JClass<'local>,
    owner: JObject<'local>,
    layout: JObject<'local>,
    pictures: JObjectArray<'local>,
) {
    let result = catch_unwind(AssertUnwindSafe(|| show_pictures(&mut env, &owner, &layout, &pictures)));
    if !matches!(result, Ok(Ok(()))) && matches!(env.exception_check(), Ok(false)) {
        let _ = env.throw_new("java/lang/IllegalStateException", "Unable to display message pictures");
    }
}
