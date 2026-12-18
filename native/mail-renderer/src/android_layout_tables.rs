//! Table policy and mounting onto stock Android widgets.
use jni::JNIEnv;
use jni::errors::Result;
use jni::objects::{JObject, JObjectArray, JValue};
use crate::android_layout::{add_view, block_view, byte, children, dimension, float, object, px, set_margin, style};

const ELEMENT: &str = "org/smallthingz/blitz/ViewTree$Element";
const TEXT_VIEW: &str = "android/widget/TextView";
const STRING: &str = "java/lang/String";
const MATCH_PARENT: i32 = -1;
const WRAP_CONTENT: i32 = -2;
const TABLE: i8 = 6;
const GROUP: i8 = 7;
const ROW: i8 = 8;
const CELL: i8 = 9;

fn element(env: &mut JNIEnv, node: &JObject) -> Result<bool> {
    Ok(!node.is_null() && env.is_instance_of(node, ELEMENT)?)
}

fn whitespace(env: &mut JNIEnv, item: &JObject) -> Result<bool> {
    if item.is_null() || !env.is_instance_of(item, STRING)? { return Ok(false); }
    // Match Java trim(), which intentionally retains non-ASCII whitespace.
    let trimmed = env.call_method(item, "trim", "()Ljava/lang/String;", &[])?.l()?;
    let trimmed = env.auto_local(trimmed);
    env.call_method(&trimmed, "isEmpty", "()Z", &[])?.z()
}

fn only_element<'local>(env: &mut JNIEnv<'local>, kids: &JObjectArray) -> Result<Option<JObject<'local>>> {
    let mut sole = None;
    for i in 0..env.get_array_length(kids)? {
        let item = env.get_object_array_element(kids, i)?;
        if whitespace(env, &item)? {
            env.delete_local_ref(item)?;
        } else if sole.is_some() || !element(env, &item)? {
            env.delete_local_ref(item)?;
            if let Some(previous) = sole.take() { env.delete_local_ref(previous)?; }
            return Ok(None);
        } else { sole = Some(item); }
    }
    Ok(sole)
}

fn plain_edges(env: &mut JNIEnv, style: &JObject) -> Result<bool> {
    for name in ["border", "padLeft", "padRight", "marginLeft", "marginRight"] {
        if float(env, style, name)? != 0.0 { return Ok(false); }
    }
    Ok(true)
}

fn artwork_width(env: &mut JNIEnv, cell: &JObject) -> Result<Option<f32>> {
    if byte(env, cell, "kind")? != CELL || byte(env, cell, "colspan")? != 1 { return Ok(None); }
    let s = style(env, cell)?;
    let s = env.auto_local(s);
    if !float(env, &s, "width")?.is_nan() || !plain_edges(env, &s)? { return Ok(None); }
    let kids = children(env, cell)?;
    let kids = env.auto_local(kids);
    let Some(image) = only_element(env, &kids)? else { return Ok(None) };
    let image = env.auto_local(image);
    if !env.get_field(&image, "autoArtworkColumn", "Z")?.z()? { return Ok(None); }
    let s = style(env, &image)?;
    let s = env.auto_local(s);
    if !plain_edges(env, &s)? { return Ok(None); }
    Ok(Some(float(env, &s, "width")?))
}

#[derive(Clone, Copy, Eq, Ord, PartialEq, PartialOrd)]
enum Content { Empty, Artwork, Flow }

fn content_kind(env: &mut JNIEnv, node: &JObject) -> Result<Content> {
    if byte(env, node, "tag")? == 2 { return Ok(Content::Artwork); }
    if byte(env, node, "kind")? == TABLE { return Ok(Content::Flow); }
    let kids = children(env, node)?;
    let kids = env.auto_local(kids);
    let mut kind = Content::Empty;
    for i in 0..env.get_array_length(&kids)? {
        let item = env.get_object_array_element(&kids, i)?;
        let item = env.auto_local(item);
        if element(env, &item)? {
            kind = kind.max(content_kind(env, &item)?);
            if kind == Content::Flow { return Ok(kind); }
        } else if !item.is_null() && env.is_instance_of(&item, STRING)? && !whitespace(env, &item)? {
            return Ok(Content::Flow);
        }
    }
    Ok(kind)
}

struct Columns<'local> {
    flexible: u128,
    reserved: u128,
    supported: bool,
    single_column_rows: bool,
    one_artwork_column: bool,
    rows: i32,
    only_row: Option<JObjectArray<'local>>,
}

impl<'local> Columns<'local> {
    fn new() -> Self {
        Self {
            flexible: 0, reserved: 0, supported: true, single_column_rows: true,
            one_artwork_column: true, rows: 0, only_row: None,
        }
    }

    fn include_row(&mut self, env: &mut JNIEnv<'local>, node: &JObject) -> Result<()> {
        let kids = children(env, node)?;
        let sole = only_element(env, &kids)?.map(|item| env.auto_local(item));
        self.single_column_rows &= if let Some(sole) = &sole {
            if byte(env, sole, "kind")? != CELL || byte(env, sole, "colspan")? != 1 {
                false
            } else {
                let s = style(env, sole)?;
                let s = env.auto_local(s);
                !(float(env, &s, "width")? >= 0.0)
            }
        } else { false };
        self.rows += 1;
        if self.one_artwork_column {
            self.one_artwork_column = if let Some(sole) = &sole { artwork_width(env, sole)?.is_some() } else { false };
        }
        self.include_columns(env, &kids)?;
        if self.rows == 1 {
            self.only_row = Some(kids);
        } else {
            env.delete_local_ref(kids)?;
            if let Some(first) = self.only_row.take() { env.delete_local_ref(first)?; }
        }
        Ok(())
    }

    fn include_columns(&mut self, env: &mut JNIEnv, kids: &JObjectArray) -> Result<()> {
        if !self.supported { return Ok(()); }
        let mut column = 0;
        for i in 0..env.get_array_length(kids)? {
            let cell = env.get_object_array_element(kids, i)?;
            let cell = env.auto_local(cell);
            if !element(env, &cell)? { continue; }
            let span = i32::from(byte(env, &cell, "colspan")?);
            let end = column + span;
            // The projection emits spans of 1..=32; don't shift an invalid range.
            if span <= 0 || end > 128 {
                self.supported = false;
                return Ok(());
            }
            let mask = (u128::MAX >> (128 - span)) << column;
            let s = style(env, &cell)?;
            let s = env.auto_local(s);
            if float(env, &s, "width")? >= 0.0 {
                self.reserved |= mask;
            } else {
                match content_kind(env, &cell)? {
                    Content::Flow => self.flexible |= mask,
                    Content::Artwork if span == 1 => self.reserved |= mask,
                    _ => {}
                }
            }
            column = end;
        }
        Ok(())
    }

    fn stretch(&self, env: &mut JNIEnv, table: &JObject) -> Result<()> {
        if !self.supported { return Ok(()); }
        if self.one_artwork_column && self.rows > 0 { stretch_column(env, table, 0)?; }
        let mut mask = self.flexible & !self.reserved;
        while mask != 0 {
            stretch_column(env, table, mask.trailing_zeros() as i32)?;
            mask &= mask - 1;
        }
        Ok(())
    }
}

fn stretch_column(env: &mut JNIEnv, table: &JObject, column: i32) -> Result<()> {
    env.call_method(table, "setColumnStretchable", "(IZ)V", &[JValue::Int(column), JValue::Bool(1)])?;
    Ok(())
}

fn contains_table(env: &mut JNIEnv, node: &JObject) -> Result<bool> {
    let kids = children(env, node)?;
    let kids = env.auto_local(kids);
    for i in 0..env.get_array_length(&kids)? {
        let item = env.get_object_array_element(&kids, i)?;
        let item = env.auto_local(item);
        if element(env, &item)? {
            let kind = byte(env, &item, "kind")?;
            if kind == TABLE || (!matches!(kind, 1 | 2) && contains_table(env, &item)?) {
                return Ok(true);
            }
        }
    }
    Ok(false)
}

pub(crate) fn nested_cell(env: &mut JNIEnv, node: &JObject) -> Result<bool> {
    Ok(byte(env, node, "kind")? == CELL && byte(env, node, "colspan")? == 1 && contains_table(env, node)?)
}

pub(crate) fn has_nested_cell(env: &mut JNIEnv, row: &JObject) -> Result<bool> {
    let kids = children(env, row)?;
    let kids = env.auto_local(kids);
    for i in 0..env.get_array_length(&kids)? {
        let item = env.get_object_array_element(&kids, i)?;
        let item = env.auto_local(item);
        if element(env, &item)? && nested_cell(env, &item)? { return Ok(true); }
    }
    Ok(false)
}

fn artwork_widths(env: &mut JNIEnv, kids: &JObjectArray, density: f32) -> Result<Option<Vec<f32>>> {
    let mut widths = Vec::new();
    for i in 0..env.get_array_length(kids)? {
        let item = env.get_object_array_element(kids, i)?;
        let item = env.auto_local(item);
        if element(env, &item)? {
            let Some(width) = artwork_width(env, &item)? else { return Ok(None) };
            let width = width * density;
            if widths.len() == 128 || !(width >= 0.5) { return Ok(None); }
            widths.push(width);
        } else if !whitespace(env, &item)? { return Ok(None); }
    }
    Ok((widths.len() >= 2).then_some(widths))
}

fn child_count(env: &mut JNIEnv, parent: &JObject) -> Result<i32> {
    env.call_method(parent, "getChildCount", "()I", &[])?.i()
}

fn child_at<'local>(env: &mut JNIEnv<'local>, parent: &JObject, index: i32) -> Result<JObject<'local>> {
    env.call_method(parent, "getChildAt", "(I)Landroid/view/View;", &[JValue::Int(index)])?.l()
}

fn inline_artwork(env: &mut JNIEnv, table: &JObject, kids: &JObjectArray, density: f32) -> Result<()> {
    env.with_local_frame(48, |env| -> Result<()> {
        let row = child_at(env, table, 0)?;
        let count = child_count(env, &row)?;
        if !(2..=16).contains(&count) { return Ok(()); }
        let mut index = 0;
        let mut spacing = -1;
        let leaves = env.new_object_array(count, TEXT_VIEW, JObject::null())?;
        for offset in 0..env.get_array_length(kids)? {
            let cell = env.get_object_array_element(kids, offset)?;
            let cell = env.auto_local(cell);
            if whitespace(env, &cell)? { continue; }
            if !element(env, &cell)? || index >= count
                || byte(env, &cell, "kind")? != CELL || byte(env, &cell, "colspan")? != 1
            {
                return Ok(());
            }
            let kids = children(env, &cell)?;
            let kids = env.auto_local(kids);
            let Some(image) = only_element(env, &kids)? else { return Ok(()) };
            let image = env.auto_local(image);
            let track = byte(env, &image, "inlineTrackSpacing")?;
            if track < 0 { return Ok(()); }
            let alt = object(env, &image, "alt", "Ljava/lang/String;")?;
            let alt = env.auto_local(alt);
            if env.call_method(&alt, "length", "()I", &[])?.i()? > 256 { return Ok(()); }
            let s = style(env, &image)?;
            let s = env.auto_local(s);
            if env.get_field(&s, "format", "S")?.s()? >> 7 != 0 || (spacing >= 0 && track != spacing) {
                return Ok(());
            }
            let host = child_at(env, &row, index)?;
            let host = env.auto_local(host);
            if child_count(env, &host)? != 1 { return Ok(()); }
            let leaf = child_at(env, &host, 0)?;
            let leaf = env.auto_local(leaf);
            if leaf.is_null() || !env.is_instance_of(&leaf, TEXT_VIEW)? { return Ok(()); }
            env.set_object_array_element(&leaves, index, &leaf)?;
            index += 1;
            spacing = track;
        }
        if index == count {
            let min = env.new_float_array(count)?;
            let widths = env.new_float_array(count)?;
            env.set_field(table, "inlineArtwork", "[Landroid/widget/TextView;", JValue::Object(&leaves))?;
            env.set_field(table, "inlineSpacing", "I", JValue::Int(px(density, f64::from(spacing))))?;
            env.set_field(table, "inlineMetricsDirty", "Z", JValue::Bool(1))?;
            env.set_field(table, "inlineMinWidths", "[F", JValue::Object(&min))?;
            env.set_field(table, "artworkWidths", "[F", JValue::Object(&widths))?;
        }
        Ok(())
    })
}

fn add_table_children<'local>(
    env: &mut JNIEnv<'local>, host: &JObject, table: &JObject, kids: &JObjectArray,
    columns: &mut Option<Columns<'local>>, density: f32,
) -> Result<()> {
    for i in 0..env.get_array_length(kids)? {
        let node = env.get_object_array_element(kids, i)?;
        let node = env.auto_local(node);
        if !element(env, &node)? { continue; }
        let kind = byte(env, &node, "kind")?;
        if kind == GROUP {
            let nested = children(env, &node)?;
            let nested = env.auto_local(nested);
            add_table_children(env, host, table, &nested, columns, density)?;
        } else {
            if let Some(columns) = columns.as_mut().filter(|_| kind == ROW) {
                columns.include_row(env, &node)?;
            }
            env.with_local_frame(32, |env| -> Result<()> {
                let view = block_view(env, host, &node, density, &JObject::null(), "")?;
                let params = env.new_object("android/widget/TableLayout$LayoutParams", "(II)V",
                    &[JValue::Int(MATCH_PARENT), JValue::Int(WRAP_CONTENT)])?;
                add_view(env, table, &view, &params)
            })?;
        }
    }
    Ok(())
}

pub(crate) fn configure_table(
    env: &mut JNIEnv, host: &JObject, table: &JObject, node: &JObject, plan: &JObject, density: f32,
) -> Result<()> {
    let s = style(env, node)?;
    let s = env.auto_local(s);
    let full_width = float(env, &s, "width")? == -1.0;
    let mut columns = full_width.then(Columns::new);
    env.call_method(table, "setShrinkAllColumns", "(Z)V", &[JValue::Bool(1)])?;
    if full_width {
        let rtl = env.get_field(&s, "format", "S")?.s()? & 8 != 0;
        env.call_method(table, "setLayoutDirection", "(I)V", &[JValue::Int(i32::from(rtl))])?;
    }
    let windowed = !plan.is_null();
    let kids = if windowed {
        let reps = object(env, plan, "representatives", "Ljava/util/List;")?;
        let reps = env.auto_local(reps);
        JObjectArray::from(env.call_method(&reps, "toArray", "()[Ljava/lang/Object;", &[])?.l()?)
    } else {
        children(env, node)?
    };
    let kids = env.auto_local(kids);
    add_table_children(env, host, table, &kids, &mut columns, density)?;
    if let Some(columns) = columns {
        columns.stretch(env, table)?;
        let selected = object(env, host, "windowedTable", "Lorg/smallthingz/blitz/TablePlan;")?;
        let selected = env.auto_local(selected);
        if selected.is_null() {
            let single = columns.single_column_rows && columns.rows > 0 && child_count(env, table)? == columns.rows;
            env.set_field(table, "singleColumnRows", "Z", JValue::Bool(u8::from(single)))?;
        }
        if let Some(row) = columns.only_row {
            let row = env.auto_local(row);
            if !windowed && child_count(env, table)? == 1 {
                if let Some(widths) = artwork_widths(env, &row, density)? {
                    let output = env.new_float_array(widths.len() as i32)?;
                    let output = env.auto_local(output);
                    env.set_float_array_region(&output, 0, &widths)?;
                    env.set_field(table, "artworkWidths", "[F", JValue::Object(&output))?;
                } else {
                    inline_artwork(env, table, &row, density)?;
                }
            }
        }
    }
    Ok(())
}

pub(crate) fn configure_row(
    env: &mut JNIEnv, host: &JObject, row: &JObject, node: &JObject, density: f32,
) -> Result<()> {
    let kids = children(env, node)?;
    let kids = env.auto_local(kids);
    for i in 0..env.get_array_length(&kids)? {
        env.with_local_frame(32, |env| -> Result<()> {
            let cell = env.get_object_array_element(&kids, i)?;
            if !element(env, &cell)? { return Ok(()); }
            let s = style(env, &cell)?;
            let width = dimension(density, float(env, &s, "width")?, WRAP_CONTENT);
            let css_height = float(env, &s, "height")?;
            let height = dimension(density, css_height, WRAP_CONTENT);
            let params = env.new_object("android/widget/TableRow$LayoutParams", "(II)V",
                &[JValue::Int(width), JValue::Int(height)])?;
            let span = i32::from(byte(env, &cell, "colspan")?);
            env.set_field(&params, "span", "I", JValue::Int(span))?;
            set_margin(env, &params, &s, density)?;
            let child = block_view(env, host, &cell, density, &JObject::null(), "")?;
            let contents = children(env, &cell)?;
            if let Some(image) = only_element(env, &contents)? {
                let vertical = byte(env, &image, "cellImageVertical")?;
                if vertical != 0 && css_height.is_nan() {
                    // Preserve the actual cell's row fill and align the existing image within it.
                    env.set_field(&params, "height", "I", JValue::Int(MATCH_PARENT))?;
                    let gravity = 0x0080_0003 | if vertical == 1 { 0x10 } else { 0x50 };
                    env.call_method(&child, "setGravity", "(I)V", &[JValue::Int(gravity)])?;
                }
            }
            add_view(env, row, &child, &params)
        })?;
    }
    Ok(())
}
