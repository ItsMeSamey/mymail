//! Intrinsic span layout and eligibility. Child measuring and mounting still use
//! the real Android views and fonts.
use std::panic::{AssertUnwindSafe, catch_unwind};

use jni::JNIEnv;
use jni::errors::{Error, Result};
use jni::objects::{JByteArray, JClass, JFloatArray, JObject, JObjectArray, JValue};
use jni::sys::jint;

const SPANS: &str = "Lorg/smallthingz/blitz/ViewTree$Spans;";
const TEXT_VIEW: &str = "android/widget/TextView";
const MEASURE_SPEC: &str = "android/view/View$MeasureSpec";
const UNSPECIFIED: jint = 0;
const EXACTLY: jint = 1 << 30;

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_SpanTable_accessibilityNative(
    mut env: JNIEnv,
    table: JObject,
    info: JObject,
) {
    let result = catch_unwind(AssertUnwindSafe(|| accessibility(&mut env, &table, &info)));
    finish(&mut env, result);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_SpanTable_addCell(
    mut env: JNIEnv,
    table: JObject,
    cell: JObject,
) {
    let result = catch_unwind(AssertUnwindSafe(|| add_cell(&mut env, &table, &cell)));
    finish(&mut env, result);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_SpanTable_measureNative(
    mut env: JNIEnv,
    table: JObject,
    width: jint,
    height: jint,
) {
    let result = catch_unwind(AssertUnwindSafe(|| measure(&mut env, &table, width, height)));
    finish(&mut env, result);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_SpanTable_layoutNative(
    mut env: JNIEnv,
    table: JObject,
) {
    let result = catch_unwind(AssertUnwindSafe(|| layout(&mut env, &table)));
    finish(&mut env, result);
}

fn finish(env: &mut JNIEnv, result: std::thread::Result<Result<()>>) {
    if !matches!(result, Ok(Ok(()))) && matches!(env.exception_check(), Ok(false)) {
        let _ = env.throw_new("java/lang/IllegalStateException", "Mail span table failed");
    }
}

fn spans<'local>(env: &mut JNIEnv<'local>, table: &JObject) -> Result<JObject<'local>> {
    env.get_field(table, "spans", SPANS)?.l()
}

fn count(env: &mut JNIEnv, group: &JObject) -> Result<jint> {
    env.call_method(group, "getChildCount", "()I", &[])?.i()
}

fn child<'local>(env: &mut JNIEnv<'local>, group: &JObject, index: jint) -> Result<JObject<'local>> {
    env.call_method(
        group, "getChildAt", "(I)Landroid/view/View;", &[JValue::Int(index)],
    )?.l()
}

fn text_child<'local>(
    env: &mut JNIEnv<'local>,
    group: &JObject,
    text_class: &JClass,
) -> Result<Option<JObject<'local>>> {
    if count(env, group)? != 1 {
        return Ok(None);
    }
    let text = child(env, group, 0)?;
    Ok((!text.is_null() && env.is_instance_of(&text, text_class)?).then_some(text))
}

fn layout_dimensions(env: &mut JNIEnv, view: &JObject) -> Result<(jint, jint)> {
    Ok((
        env.call_method(view, "getMeasuredWidth", "()I", &[])?.i()?,
        env.call_method(view, "getMeasuredHeight", "()I", &[])?.i()?,
    ))
}

fn set_dimensions(env: &mut JNIEnv, table: &JObject, width: jint, height: jint) -> Result<()> {
    env.call_method(
        table, "setMeasuredDimension", "(II)V", &[JValue::Int(width), JValue::Int(height)],
    )?;
    Ok(())
}

fn measure_cell(env: &mut JNIEnv, view: &JObject, width: jint, height: jint) -> Result<()> {
    env.call_method(view, "measure", "(II)V", &[JValue::Int(width), JValue::Int(height)])?;
    Ok(())
}

fn exact(env: &mut JNIEnv, specs: &JClass, size: jint) -> Result<jint> {
    env.call_static_method(
        specs, "makeMeasureSpec", "(II)I", &[JValue::Int(size), JValue::Int(EXACTLY)],
    )?.i()
}

fn layout_spec(env: &mut JNIEnv, specs: &JClass, spec: jint, member: &str) -> Result<jint> {
    env.call_static_method(specs, member, "(I)I", &[JValue::Int(spec)])?.i()
}

fn round(value: f32) -> jint {
    (f64::from(value) + 0.5).floor() as jint
}

fn extent(boxes: &[f32], index: usize) -> jint {
    round(boxes[index] + boxes[index + 2]).wrapping_sub(round(boxes[index]))
}

fn measure(env: &mut JNIEnv, table: &JObject, width_spec: jint, height_spec: jint) -> Result<()> {
    if !env.get_field(table, "failed", "Z")?.z()? {
        if let Some(boxes) = measured_boxes(env, table, width_spec, height_spec)? {
            let array = env.new_float_array(boxes.len() as jint)?;
            env.set_float_array_region(&array, 0, &boxes)?;
            env.set_field(table, "boxes", "[F", JValue::Object(array.as_ref()))?;
            return set_dimensions(env, table, round(boxes[0]), round(boxes[1]));
        }
        env.set_field(table, "failed", "Z", JValue::Bool(1))?;
        env.set_field(table, "boxes", "[F", JValue::Object(&JObject::null()))?;
        env.call_method(table, "setVisibility", "(I)V", &[JValue::Int(4)])?; // INVISIBLE
        env.call_method(table, "postUnsupported", "()V", &[])?;
    }
    set_dimensions(env, table, 0, 0)
}

fn measured_boxes(
    env: &mut JNIEnv,
    table: &JObject,
    width_spec: jint,
    height_spec: jint,
) -> Result<Option<Vec<f32>>> {
    let specs = env.find_class(MEASURE_SPEC)?;
    let width = layout_spec(env, &specs, width_spec, "getSize")?;
    let text_class = env.find_class(TEXT_VIEW)?;
    let spans = spans(env, table)?;
    let cells = JObjectArray::from(env.get_field(&spans, "cells", "[Lorg/smallthingz/blitz/ViewTree$Element;")?.l()?);
    let count = count(env, table)?;
    let mut sizes = vec![0.; env.get_array_length(&cells)? as usize * 2];
    let mut single_line = true;
    for i in 0..count {
        let (one_line, w, h) = env.with_local_frame(16, |env| {
            let cell = child(env, table, i)?;
            measure_cell(env, &cell, UNSPECIFIED, UNSPECIFIED)?;
            let one_line = if let Some(text) = text_child(env, &cell, &text_class)? {
                env.call_method(&text, "getLineCount", "()I", &[])?.i()? == 1
            } else {
                false
            };
            let (w, h) = layout_dimensions(env, &cell)?;
            Ok::<_, Error>((one_line, w, h))
        })?;
        single_line &= one_line;
        let at = i as usize * 2;
        let Some(size) = sizes.get_mut(at..at + 2) else {
            env.throw_new("java/lang/ArrayIndexOutOfBoundsException", at.to_string())?;
            return Err(Error::JavaException);
        };
        size.copy_from_slice(&[w as f32, h as f32]);
    }
    if !single_line || layout_spec(env, &specs, width_spec, "getMode")? == UNSPECIFIED {
        return Ok(None);
    }
    let rows = env.get_field(&spans, "rows", "I")?.i()? as usize;
    let columns = env.get_field(&spans, "columns", "I")?.i()? as usize;
    let places = JByteArray::from(env.get_field(&spans, "places", "[B")?.l()?);
    let places = env.convert_byte_array(places)?;
    let density = env.get_field(table, "density", "F")?.f()?;
    let gap_x = env.get_field(&spans, "gapX", "F")?.f()? * density;
    let gap_y = env.get_field(&spans, "gapY", "F")?.f()? * density;
    let rtl = env.get_field(table, "rtl", "Z")?.z()?;
    let Some(boxes) = crate::layout_intrinsic_table(rows, columns, &places, &sizes, [gap_x, gap_y], width as f32, rtl) else {
        return Ok(None);
    };
    if boxes.len() != 2 + count as usize * 4 || round(boxes[0]) > width
        || (layout_spec(env, &specs, height_spec, "getMode")? != UNSPECIFIED
            && round(boxes[1]) > layout_spec(env, &specs, height_spec, "getSize")?)
    {
        return Ok(None);
    }

    let mut fits = true;
    for i in 0..count {
        fits &= env.with_local_frame(16, |env| {
            let at = 2 + i as usize * 4;
            let cell = child(env, table, i)?;
            let w_spec = exact(env, &specs, extent(&boxes, at))?;
            let h_spec = exact(env, &specs, extent(&boxes, at + 1))?;
            measure_cell(env, &cell, w_spec, h_spec)?;
            let (w, h) = layout_dimensions(env, &cell)?;
            let at = i as usize * 2;
            if (w as f32) < sizes[at] || (h as f32) < sizes[at + 1] {
                return Ok::<_, Error>(false);
            }
            let text = child(env, &cell, 0)?;
            Ok(env.call_method(&text, "getLineCount", "()I", &[])?.i()? == 1)
        })?;
    }
    Ok(fits.then_some(boxes))
}

fn layout(env: &mut JNIEnv, table: &JObject) -> Result<()> {
    let array = JFloatArray::from(env.get_field(table, "boxes", "[F")?.l()?);
    if array.is_null() {
        return Ok(());
    }
    let mut boxes = vec![0.; env.get_array_length(&array)? as usize];
    env.get_float_array_region(&array, 0, &mut boxes)?;
    for i in 0..count(env, table)? {
        let at = 2 + i as usize * 4;
        let x = round(boxes[at]);
        let y = round(boxes[at + 1]);
        env.with_local_frame(16, |env| {
            let cell = child(env, table, i)?;
            let (w, h) = layout_dimensions(env, &cell)?;
            env.call_method(&cell, "layout", "(IIII)V", &[
                JValue::Int(x), JValue::Int(y), JValue::Int(x.wrapping_add(w)),
                JValue::Int(y.wrapping_add(h)),
            ])?;
            Ok::<_, Error>(())
        })?;
    }
    if !env.get_field(table, "notified", "Z")?.z()? {
        env.set_field(table, "notified", "Z", JValue::Bool(1))?;
        env.call_method(table, "postReady", "()V", &[])?;
    }
    Ok(())
}

fn accessibility(env: &mut JNIEnv, table: &JObject, info: &JObject) -> Result<()> {
    let class_name = env.new_string("android.widget.TableLayout")?;
    env.call_method(info, "setClassName", "(Ljava/lang/CharSequence;)V", &[JValue::Object(class_name.as_ref())])?;
    let spans = spans(env, table)?;
    let rows = env.get_field(&spans, "rows", "I")?.i()?;
    let columns = env.get_field(&spans, "columns", "I")?.i()?;
    let collection = env.call_static_method(
        "android/view/accessibility/AccessibilityNodeInfo$CollectionInfo",
        "obtain",
        "(IIZ)Landroid/view/accessibility/AccessibilityNodeInfo$CollectionInfo;",
        &[JValue::Int(rows), JValue::Int(columns), JValue::Bool(0)],
    )?.l()?;
    env.call_method(
        info, "setCollectionInfo",
        "(Landroid/view/accessibility/AccessibilityNodeInfo$CollectionInfo;)V",
        &[JValue::Object(&collection)],
    )?;
    Ok(())
}

fn add_cell(env: &mut JNIEnv, table: &JObject, cell: &JObject) -> Result<()> {
    let index = count(env, table)? * 3;
    env.call_method(cell, "setImportantForAccessibility", "(I)V", &[JValue::Int(2)])?; // NO
    let text_class = env.find_class(TEXT_VIEW)?;
    if let Some(text) = text_child(env, cell, &text_class)? {
        let spans = spans(env, table)?;
        let places = JByteArray::from(env.get_field(&spans, "places", "[B")?.l()?);
        let mut place = [0; 3];
        env.get_byte_array_region(&places, index, &mut place)?;
        env.call_method(
            table, "attachCellAccessibility", "(Landroid/view/View;III)V", &[
                JValue::Object(&text), JValue::Int(place[0].into()),
                JValue::Int(place[2].into()), JValue::Int(place[1].into()),
            ],
        )?;
    }
    env.call_method(table, "addView", "(Landroid/view/View;)V", &[JValue::Object(cell)])?;
    Ok(())
}
