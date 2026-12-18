//! Custom reader measure policy around stock Android super measurement and layout.

use std::panic::{AssertUnwindSafe, catch_unwind};

use jni::JNIEnv;
use jni::errors::Result;
use jni::objects::{JFloatArray, JIntArray, JObject, JObjectArray, JValue};
use jni::sys::jint;

const FULL: &str = "org/smallthingz/blitz/EmailHtmlView$FullWidthTable";
const ROW: &str = "org/smallthingz/blitz/EmailHtmlView$NestedTableRow";
const CELL: &str = "org/smallthingz/blitz/EmailHtmlView$NestedTableCell";
const POSITIONED: &str = "org/smallthingz/blitz/EmailHtmlView$PositionedBlockParams";
const IMAGE: &str = "org/smallthingz/blitz/EmailHtmlView$MessageImageSpan";
const ITERATOR: &str = "android/icu/text/BreakIterator";
const LAYOUT: &str = "android/text/Layout";
const VIEW: &str = "android/view/View";
const EXACTLY: i32 = 0x4000_0000;
const SIZE_MASK: i32 = 0x3fff_ffff;
const RTL: i32 = 1;
const WRAP_CONTENT: i32 = -2;
const CAPACITY: usize = 4;

fn integer(env: &mut JNIEnv, object: &JObject, field: &str) -> Result<i32> {
    env.get_field(object, field, "I")?.i()
}

fn flag(env: &mut JNIEnv, object: &JObject, field: &str) -> Result<bool> {
    env.get_field(object, field, "Z")?.z()
}

fn set_integer(env: &mut JNIEnv, object: &JObject, field: &str, value: i32) -> Result<()> {
    env.set_field(object, field, "I", JValue::Int(value))
}

fn set_flag(env: &mut JNIEnv, object: &JObject, field: &str, value: bool) -> Result<()> {
    env.set_field(object, field, "Z", JValue::Bool(u8::from(value)))
}

fn call_i(env: &mut JNIEnv, object: &JObject, method: &str) -> Result<i32> {
    env.call_method(object, method, "()I", &[])?.i()
}

fn child<'local>(env: &mut JNIEnv<'local>, view: &JObject, at: i32) -> Result<JObject<'local>> {
    env.call_method(view, "getChildAt", "(I)Landroid/view/View;", &[JValue::Int(at)])?.l()
}

fn params<'local>(env: &mut JNIEnv<'local>, view: &JObject) -> Result<JObject<'local>> {
    env.call_method(view, "getLayoutParams", "()Landroid/view/ViewGroup$LayoutParams;", &[])?.l()
}

fn parent<'local>(env: &mut JNIEnv<'local>, view: &JObject) -> Result<JObject<'local>> {
    env.call_method(view, "getParent", "()Landroid/view/ViewParent;", &[])?.l()
}

fn force(env: &mut JNIEnv, view: &JObject) -> Result<()> {
    env.call_method(view, "forceLayout", "()V", &[])?;
    Ok(())
}

fn available_width(env: &mut JNIEnv, view: &JObject, width: i32) -> Result<i32> {
    let left = call_i(env, view, "getPaddingLeft")?;
    let right = call_i(env, view, "getPaddingRight")?;
    Ok(width.wrapping_sub(left).wrapping_sub(right))
}

fn min_inline_width(
    env: &mut JNIEnv,
    leaf: &JObject,
    text: &JObject,
    paint: &JObject,
    max_width: f32,
) -> Result<f32> {
    let len = call_i(env, text, "length")?;
    let class = env.find_class(IMAGE)?;
    let spans = JObjectArray::from(env.call_method(
        text,
        "getSpans",
        "(IILjava/lang/Class;)[Ljava/lang/Object;",
        &[JValue::Int(0), JValue::Int(len), JValue::Object(&class)],
    )?.l()?);
    if env.get_array_length(&spans)? > 0 {
        return Ok(max_width);
    }
    let locale = env.call_method(leaf, "getTextLocale", "()Ljava/util/Locale;", &[])?.l()?;
    let lines = env.call_static_method(
        ITERATOR,
        "getLineInstance",
        "(Ljava/util/Locale;)Landroid/icu/text/BreakIterator;",
        &[JValue::Object(&locale)],
    )?.l()?;
    let string = env.call_method(text, "toString", "()Ljava/lang/String;", &[])?.l()?;
    env.call_method(&lines, "setText", "(Ljava/lang/String;)V", &[JValue::Object(&string)])?;
    let mut start = call_i(env, &lines, "first")?;
    let mut minimum = 0.0f32;
    loop {
        let end = call_i(env, &lines, "next")?;
        if end == -1 {
            break;
        }
        let mut ink_end = end;
        while ink_end > start
            && env.call_method(text, "charAt", "(I)C", &[JValue::Int(ink_end - 1)])?.c()? == u16::from(b' ')
        {
            ink_end -= 1;
        }
        let width = env.call_static_method(
            LAYOUT,
            "getDesiredWidth",
            "(Ljava/lang/CharSequence;IILandroid/text/TextPaint;)F",
            &[JValue::Object(text), JValue::Int(start), JValue::Int(ink_end), JValue::Object(paint)],
        )?.f()?;
        minimum = if minimum.is_nan() || width.is_nan() { f32::NAN } else { minimum.max(width) };
        start = end;
    }
    Ok(minimum)
}

fn read_floats(env: &mut JNIEnv, values: &JFloatArray) -> Result<Vec<f32>> {
    let mut out = vec![0.0; env.get_array_length(values)? as usize];
    env.get_float_array_region(values, 0, &mut out)?;
    Ok(out)
}

fn measure_full(env: &mut JNIEnv, table: &JObject, width_spec: i32) -> Result<()> {
    let width = width_spec & SIZE_MASK;
    let exact = width_spec & !SIZE_MASK == EXACTLY && width > 0;
    set_flag(env, table, "measuringExactWidth", exact)?;
    let artwork = JFloatArray::from(env.get_field(table, "artworkWidths", "[F")?.l()?);
    if artwork.is_null() {
        return Ok(());
    }
    let available = if exact { available_width(env, table, width)? } else { 0 };
    let row = child(env, table, 0)?;
    let leaves = JObjectArray::from(env.get_field(table, "inlineArtwork", "[Landroid/widget/TextView;")?.l()?);
    let inline = !leaves.is_null();
    let minima = JFloatArray::from(env.get_field(table, "inlineMinWidths", "[F")?.l()?);
    let mut widths = read_floats(env, &artwork)?;
    let mut min_widths = if inline { read_floats(env, &minima)? } else { Vec::new() };
    let dirty = flag(env, table, "inlineMetricsDirty")?;
    if dirty {
        for (i, full) in widths.iter_mut().enumerate() {
            let (max, min) = env.with_local_frame(16, |env| -> Result<(f32, f32)> {
                let leaf = env.get_object_array_element(&leaves, i as i32)?;
                let text = env.call_method(&leaf, "getText", "()Ljava/lang/CharSequence;", &[])?.l()?;
                let paint = env.call_method(&leaf, "getPaint", "()Landroid/text/TextPaint;", &[])?.l()?;
                let max = env.call_static_method(
                    LAYOUT,
                    "getDesiredWidth",
                    "(Ljava/lang/CharSequence;Landroid/text/TextPaint;)F",
                    &[JValue::Object(&text), JValue::Object(&paint)],
                )?.f()?;
                Ok((max, min_inline_width(env, &leaf, &text, &paint, max)?))
            })?;
            *full = max;
            min_widths[i] = min;
        }
        env.set_float_array_region(&artwork, 0, &widths)?;
        env.set_float_array_region(&minima, 0, &min_widths)?;
    }
    set_flag(env, table, "inlineMetricsDirty", false)?;
    let total: f64 = widths.iter().map(|&w| f64::from(w)).sum();
    let minimum: f64 = if inline {
        min_widths.iter().map(|&w| f64::from(w)).sum()
    } else {
        widths.iter().map(|&w| f64::from((f64::from(w) + 0.5).floor() as i32)).sum()
    };
    let spacing = integer(env, table, "inlineSpacing")?;
    let tracks = available.wrapping_sub(spacing.wrapping_mul(widths.len() as i32 + 1));
    let fits = total > 0.0 && f64::from(tracks) >= minimum;
    let shrink = fits && inline && f64::from(tracks) < total;
    let proportion = if shrink { (f64::from(tracks) - minimum) / (total - minimum) } else { 0.0 };
    let rtl = call_i(env, table, "getLayoutDirection")? == RTL;
    let mut consumed = 0.0;
    let mut last = 0i32;
    for (i, &width) in widths.iter().enumerate() {
        consumed += if shrink {
            f64::from(min_widths[i]) + proportion * f64::from(width - min_widths[i])
        } else {
            f64::from(width)
        };
        let edge = if fits {
            let position = if shrink { consumed } else { consumed * f64::from(tracks) / total };
            // Java round(double) yields a signed long before narrowing to int.
            // Test the fraction directly: adding 0.5 to position can itself round.
            let floor = position.floor();
            let rounded = if position - floor >= 0.5 { floor + 1.0 } else { floor };
            rounded as i64 as i32
        } else { 0 };
        env.with_local_frame(8, |env| -> Result<()> {
            let cell = child(env, &row, i as i32)?;
            let lp = params(env, &cell)?;
            let requested = if fits { edge.wrapping_sub(last) } else { WRAP_CONTENT };
            if inline {
                let start = if fits { spacing } else { 0 };
                let end = if i + 1 == widths.len() { start } else { 0 };
                let (left, right) = if rtl { (end, start) } else { (start, end) };
                if integer(env, &lp, "leftMargin")? != left || integer(env, &lp, "rightMargin")? != right {
                    set_integer(env, &lp, "leftMargin", left)?;
                    set_integer(env, &lp, "rightMargin", right)?;
                    force(env, &cell)?;
                    force(env, &row)?;
                }
            }
            if integer(env, &lp, "width")? != requested {
                set_integer(env, &lp, "width", requested)?;
                force(env, &cell)?;
                force(env, &row)?;
            }
            Ok(())
        })?;
        last = edge;
    }
    Ok(())
}

fn measure_row(env: &mut JNIEnv, row: &JObject) -> Result<()> {
    if flag(env, row, "hasDeferredChild")? {
        set_flag(env, row, "hasDeferredChild", false)?;
        for i in 0..call_i(env, row, "getChildCount")? {
            env.with_local_frame(8, |env| -> Result<()> {
                let cell = child(env, row, i)?;
                if !cell.is_null() && env.is_instance_of(&cell, CELL)? && flag(env, &cell, "deferred")? {
                    set_flag(env, &cell, "deferred", false)?;
                    force(env, &cell)?;
                }
                Ok(())
            })?;
        }
    }
    set_flag(env, row, "measuringRow", true)
}

fn layout_positioned(env: &mut JNIEnv, column: &JObject, left: i32, right: i32) -> Result<()> {
    if !flag(env, column, "hasPositionedBlocks")? {
        return Ok(());
    }
    let available = available_width(env, column, right.wrapping_sub(left))?;
    let start = integer(env, column, "startGravity")?;
    for i in 0..call_i(env, column, "getChildCount")? {
        env.with_local_frame(8, |env| -> Result<()> {
            let child = child(env, column, i)?;
            let lp = params(env, &child)?;
            if !lp.is_null() && env.is_instance_of(&lp, POSITIONED)? {
                let width = integer(env, &lp, "width")?;
                let left = integer(env, &lp, "leftMargin")?;
                let right = integer(env, &lp, "rightMargin")?;
                let authored = integer(env, &lp, "authoredGravity")?;
                let gravity = if width.wrapping_add(left).wrapping_add(right) > available { start } else { authored };
                set_integer(env, &lp, "gravity", gravity)?;
            }
            Ok(())
        })?;
    }
    Ok(())
}

fn deferred_probe(env: &mut JNIEnv, cell: &JObject, row: &JObject, width: i32, height: i32) -> Result<()> {
    env.call_method(cell, "setProbeSize", "(II)V", &[JValue::Int(width), JValue::Int(height)])?;
    set_flag(env, cell, "deferred", true)?;
    set_flag(env, row, "hasDeferredChild", true)?;
    force(env, row)
}

fn resolve_probe_size(env: &mut JNIEnv, spec: i32) -> Result<i32> {
    env.call_static_method(VIEW, "resolveSize", "(II)I", &[JValue::Int(0), JValue::Int(spec)])?.i()
}

fn zero_width_probe(env: &mut JNIEnv, row: &JObject, cell: &JObject) -> Result<bool> {
    if call_i(env, row, "getChildCount")? != 1 {
        return Ok(false);
    }
    let table = parent(env, row)?;
    if table.is_null() || !env.is_instance_of(&table, FULL)? {
        return Ok(false);
    }
    let lp = params(env, cell)?;
    Ok(flag(env, &table, "measuringExactWidth")?
        && (call_i(env, &table, "getChildCount")? == 1 || flag(env, &table, "singleColumnRows")?)
        && integer(env, &lp, "span")? == 1
        && integer(env, &lp, "column")? <= 0
        && !env.call_method(&table, "isColumnCollapsed", "(I)Z", &[JValue::Int(0)])?.z()?
        && env.call_method(&table, "isShrinkAllColumns", "()Z", &[])?.z()?
        && env.call_method(&table, "isColumnStretchable", "(I)Z", &[JValue::Int(0)])?.z()?)
}

fn before_cell(env: &mut JNIEnv, cell: &JObject, owner: &JObject, width: i32, height: i32) -> Result<i32> {
    const BYPASS: i32 = 0;
    const CACHE: i32 = 1;
    const HANDLED: i32 = 2;
    let row = parent(env, cell)?;
    if !flag(env, owner, "measuringBody")? || row.is_null() || !env.is_instance_of(&row, ROW)?
        || flag(env, &row, "measuringRow")? || width != height
    {
        return Ok(BYPASS);
    }
    if zero_width_probe(env, &row, cell)? {
        let w = resolve_probe_size(env, width)?;
        let h = resolve_probe_size(env, height)?;
        deferred_probe(env, cell, &row, w, h)?;
        return Ok(HANDLED);
    }
    let pass = env.get_field(owner, "measurePass", "J")?.j()?;
    if env.get_field(cell, "pass", "J")?.j()? != pass {
        env.set_field(cell, "pass", "J", JValue::Long(pass))?;
        set_integer(env, cell, "count", 0)?;
        set_integer(env, cell, "next", 0)?;
    }
    let count = integer(env, cell, "count")?;
    if count > 0 {
        let values = JIntArray::from(env.get_field(cell, "measurements", "[I")?.l()?);
        let mut measurements = [0; CAPACITY * 3];
        env.get_int_array_region(&values, 0, &mut measurements[..count as usize * 3])?;
        for probe in measurements[..count as usize * 3].chunks_exact(3) {
            if probe[0] == width {
                deferred_probe(env, cell, &row, probe[1], probe[2])?;
                return Ok(HANDLED);
            }
        }
    }
    Ok(CACHE)
}

fn after_cell(env: &mut JNIEnv, cell: &JObject, spec: i32) -> Result<()> {
    let next = integer(env, cell, "next")?;
    let values = JIntArray::from(env.get_field(cell, "measurements", "[I")?.l()?);
    let width = call_i(env, cell, "getMeasuredWidthAndState")?;
    let height = call_i(env, cell, "getMeasuredHeightAndState")?;
    env.set_int_array_region(&values, 3 * next, &[spec, width, height])?;
    set_integer(env, cell, "next", (next + 1) % CAPACITY as i32)?;
    let count = integer(env, cell, "count")?;
    set_integer(env, cell, "count", (count + 1).min(CAPACITY as i32))
}

fn dispatch<T: Default>(env: &mut JNIEnv, run: impl FnOnce(&mut JNIEnv) -> Result<T>) -> T {
    if let Ok(Ok(result)) = catch_unwind(AssertUnwindSafe(|| run(env))) {
        return result;
    }
    if matches!(env.exception_check(), Ok(false)) {
        let _ = env.throw_new("java/lang/IllegalStateException", "Unable to measure message layout");
    }
    T::default()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024FullWidthTable_beforeMeasure(
    mut env: JNIEnv,
    table: JObject,
    width: jint,
) {
    dispatch(&mut env, |env| measure_full(env, &table, width));
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024NestedTableRow_beforeMeasure(
    mut env: JNIEnv,
    row: JObject,
) {
    dispatch(&mut env, |env| measure_row(env, &row));
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024PositionedBlockColumn_beforeLayout(
    mut env: JNIEnv,
    column: JObject,
    left: jint,
    right: jint,
) {
    dispatch(&mut env, |env| layout_positioned(env, &column, left, right));
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024NestedTableCell_beforeMeasure(
    mut env: JNIEnv,
    cell: JObject,
    owner: JObject,
    width: jint,
    height: jint,
) -> jint {
    dispatch(&mut env, |env| before_cell(env, &cell, &owner, width, height))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024NestedTableCell_afterMeasure(
    mut env: JNIEnv,
    cell: JObject,
    width: jint,
) {
    dispatch(&mut env, |env| after_cell(env, &cell, width));
}
