//! Rust mount policy for stock Android mail widgets.
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::ptr::null_mut;

use jni::JNIEnv;
use jni::errors::Result;
use jni::objects::{JObject, JObjectArray, JString, JValue};
use jni::sys::jobject;

use crate::android_layout_inline::{InlineText, Run, add_plain_paragraph, add_standalone_link};
use crate::android_layout_tables::{configure_row, configure_table, has_nested_cell, nested_cell};

const ELEMENT: &str = "org/smallthingz/blitz/ViewTree$Element";
const STYLE: &str = "Lorg/smallthingz/blitz/ViewTree$Style;";
const STRING: &str = "Ljava/lang/String;";
const LINEAR: &str = "android/widget/LinearLayout";
const LINEAR_PARAMS: &str = "android/widget/LinearLayout$LayoutParams";
const FRAME_PARAMS: &str = "android/widget/FrameLayout$LayoutParams";
const MATCH_PARENT: i32 = -1;
const WRAP_CONTENT: i32 = -2;

pub(crate) fn px(density: f32, css: f64) -> i32 {
    let value = (css * f64::from(density)).clamp(-65535.0, 65535.0);
    let floor = value.floor();
    floor as i32 + i32::from(value - floor >= 0.5)
}

pub(crate) fn float(env: &mut JNIEnv, node: &JObject, name: &str) -> Result<f32> {
    env.get_field(node, name, "F")?.f()
}

pub(crate) fn byte(env: &mut JNIEnv, node: &JObject, name: &str) -> Result<i8> {
    env.get_field(node, name, "B")?.b()
}

pub(crate) fn int(env: &mut JNIEnv, node: &JObject, name: &str) -> Result<i32> {
    env.get_field(node, name, "I")?.i()
}

pub(crate) fn object<'a>(env: &mut JNIEnv<'a>, node: &JObject, name: &str,
                         sig: &str) -> Result<JObject<'a>> {
    env.get_field(node, name, sig)?.l()
}

pub(crate) fn style<'a>(env: &mut JNIEnv<'a>, node: &JObject) -> Result<JObject<'a>> {
    object(env, node, "style", STYLE)
}

pub(crate) fn children<'a>(env: &mut JNIEnv<'a>, node: &JObject) -> Result<JObjectArray<'a>> {
    object(env, node, "children", "[Ljava/lang/Object;").map(JObjectArray::from)
}

fn call(env: &mut JNIEnv, node: &JObject, name: &str, sig: &str, args: &[JValue]) -> Result<()> {
    env.call_method(node, name, sig, args)?;
    Ok(())
}

pub(crate) fn dimension(density: f32, value: f32, fallback: i32) -> i32 {
    if value == -1.0 { MATCH_PARENT }
    else if value.is_nan() { fallback }
    else { px(density, f64::from(value)).max(0) }
}

fn edges(env: &mut JNIEnv, style: &JObject, density: f32, names: [&str; 4]) -> Result<[i32; 4]> {
    let mut edges = [0; 4];
    for (value, name) in edges.iter_mut().zip(names) {
        *value = px(density, f64::from(float(env, style, name)?));
    }
    Ok(edges)
}

pub(crate) fn set_margin(env: &mut JNIEnv, params: &JObject, style: &JObject, density: f32) -> Result<()> {
    let margins = edges(env, style, density, ["marginLeft", "marginTop", "marginRight", "marginBottom"])?;
    call(env, params, "setMargins", "(IIII)V", &margins.map(JValue::Int))
}

pub(crate) fn add_view(env: &mut JNIEnv, parent: &JObject, view: &JObject, params: &JObject) -> Result<()> {
    call(env, parent, "addView", "(Landroid/view/View;Landroid/view/ViewGroup$LayoutParams;)V",
         &[JValue::Object(view), JValue::Object(params)])
}

fn decorate(env: &mut JNIEnv, view: &JObject, style: &JObject, density: f32) -> Result<()> {
    let border = px(density, f64::from(float(env, style, "border")?));
    let padding = edges(env, style, density, ["padLeft", "padTop", "padRight", "padBottom"])?;
    call(env, view, "setPadding", "(IIII)V", &padding.map(|edge| JValue::Int(edge + border)))?;
    let background = int(env, style, "background")?;
    if border > 0 {
        let surface = env.new_object("android/graphics/drawable/GradientDrawable", "()V", &[])?;
        call(env, &surface, "setColor", "(I)V", &[JValue::Int(background)])?;
        let stroke = int(env, style, "borderColor")?;
        call(env, &surface, "setStroke", "(II)V", &[JValue::Int(border), JValue::Int(stroke)])?;
        call(env, view, "setBackground", "(Landroid/graphics/drawable/Drawable;)V",
             &[JValue::Object(&surface)])?;
    } else if background != 0 {
        call(env, view, "setBackgroundColor", "(I)V", &[JValue::Int(background)])?;
    }
    Ok(())
}

fn rtl(env: &mut JNIEnv, style: &JObject) -> Result<bool> {
    Ok(env.get_field(style, "format", "S")?.s()? & 8 != 0)
}

fn params<'a>(env: &mut JNIEnv<'a>, host: &JObject, density: f32, node: &JObject,
              horizontal: bool) -> Result<JObject<'a>> {
    let style = style(env, node)?;
    let fallback = if horizontal || byte(env, node, "kind")? == 10 { WRAP_CONTENT } else { MATCH_PARENT };
    let width = dimension(density, float(env, &style, "width")?, fallback);
    let height = dimension(density, float(env, &style, "height")?, WRAP_CONTENT);
    let placement = env.call_method(node, "horizontalBoxAlign", "()B", &[])?.b()?;
    let args = [JValue::Int(width), JValue::Int(height), JValue::Int(i32::from(placement))];
    let params = if !horizontal && placement != 0 {
        env.call_method(host, "newPositionedParams", "(III)Landroid/widget/LinearLayout$LayoutParams;", &args)?.l()?
    } else {
        env.new_object(LINEAR_PARAMS, "(II)V", &args[..2])?
    };
    set_margin(env, &params, &style, density)?;
    Ok(params)
}

fn context<'a>(env: &mut JNIEnv<'a>, host: &JObject) -> Result<JObject<'a>> {
    let owner = object(env, host, "owner", "Lorg/smallthingz/blitz/EmailHtmlView;")?;
    env.call_method(&owner, "getContext", "()Landroid/content/Context;", &[])?.l()
}

fn element(env: &mut JNIEnv, value: &JObject) -> Result<bool> {
    Ok(!value.is_null() && env.is_instance_of(value, ELEMENT)?)
}

fn href<'a>(env: &mut JNIEnv<'a>, node: &JObject) -> Result<Option<JObject<'a>>> {
    if byte(env, node, "tag")? != 1 {
        return Ok(None);
    }
    let href = object(env, node, "href", STRING)?;
    if env.call_method(&href, "isEmpty", "()Z", &[])?.z()? {
        Ok(None)
    } else {
        Ok(Some(href))
    }
}

fn flush(env: &mut JNIEnv, host: &JObject, parent: &JObject, node: &JObject,
         horizontal: bool, text: &InlineText<'_>) -> Result<()> {
    if text.is_empty(env)? {
        return Ok(());
    }
    env.with_local_frame(16, |env| {
        let run = Run::new(env, host, node)?;
        let view = text.text_view(env, host, node, &run)?;
        let width = if horizontal { WRAP_CONTENT } else { MATCH_PARENT };
        let params = env.new_object(LINEAR_PARAMS, "(II)V",
            &[JValue::Int(width), JValue::Int(WRAP_CONTENT)])?;
        add_view(env, parent, &view, &params)
    })
}

struct Mount<'r, 'local> {
    host: &'r JObject<'local>,
    density: f32,
}

impl Mount<'_, '_> {
    fn fill(&self, env: &mut JNIEnv, parent: &JObject, node: &JObject,
            node_style: &JObject, horizontal: bool, base_href: &JObject, flow: &str) -> Result<()> {
        let link = href(env, node)?;
        let link = link.as_ref().unwrap_or(base_href);
        let kids = children(env, node)?;
        let count = env.get_array_length(&kids)?;
        if !horizontal && link.is_null() && count == 1 {
            let child = env.get_object_array_element(&kids, 0)?;
            if element(env, &child)? && add_standalone_link(env, self.host, parent, node, &child)? {
                return Ok(());
            }
        }
        let run = Run::new(env, self.host, node)?;
        let mut text = InlineText::new(env)?;
        let kind = byte(env, node, "kind")?;
        let tag = byte(env, node, "tag")?;
        if tag == 5 {
            text.styled_literal(env, self.host, "• ", &run, link)?;
        }
        let plain = kind == 0 && tag == 0 && link.is_null();
        let background = int(env, node_style, "background")?;
        let mut solid = plain && background as u32 >> 24 == 255;
        if solid {
            for i in 0..count {
                let negative = env.with_local_frame(16, |env| -> Result<bool> {
                    let kid = env.get_object_array_element(&kids, i)?;
                    if !element(env, &kid)? {
                        return Ok(false);
                    }
                    let s = style(env, &kid)?;
                    Ok(float(env, &s, "marginTop")? < 0.0 || float(env, &s, "marginBottom")? < 0.0)
                })?;
                if negative {
                    solid = false;
                    break;
                }
            }
        }
        let collapse = plain && !flow.is_empty();
        let mut previous_bottom: Option<f64> = None;
        let reverse = matches!(kind, 4 | 5);
        for offset in 0..count {
            let index = if reverse { count - offset - 1 } else { offset };
            let child = env.get_object_array_element(&kids, index)?;
            let child = env.auto_local(child);
            if element(env, &child)? && !matches!(byte(env, &child, "kind")?, 1 | 2) {
                flush(env, self.host, parent, node, horizontal, &text)?;
                text = InlineText::new(env)?;
                env.with_local_frame(32, |env| -> Result<()> {
                    let params = params(env, self.host, self.density, &child, horizontal)?;
                    if byte(env, &child, "kind")? == 10 {
                        let gravity = if rtl(env, node_style)? { 5 } else { 3 };
                        env.set_field(&params, "gravity", "I", JValue::Int(gravity))?;
                    }
                    if collapse {
                        let child_style = style(env, &child)?;
                        let top = f64::from(float(env, &child_style, "marginTop")?);
                        let bottom = f64::from(float(env, &child_style, "marginBottom")?);
                        let margin = if let Some(previous) = previous_bottom {
                            let collapsed = if top.is_nan() || previous.is_nan() {
                                f64::NAN
                            } else {
                                0.0_f64.max(previous.max(top)) + 0.0_f64.min(previous.min(top))
                            };
                            Some(px(self.density, collapsed) - px(self.density, previous))
                        } else if flow == "quirks" { Some(0) } else { None };
                        if let Some(margin) = margin {
                            env.set_field(&params, "topMargin", "I", JValue::Int(margin))?;
                        }
                        previous_bottom = Some(bottom);
                    }
                    if !plain || !add_plain_paragraph(env, self.host, parent, &child, &params,
                                                       if solid { background } else { 0 })? {
                        let view = self.block(env, &child, link, "")?;
                        add_view(env, parent, &view, &params)?;
                    }
                    Ok(())
                })?;
            } else {
                text.append_inline(env, self.host, &child, &run, link)?;
            }
        }
        flush(env, self.host, parent, node, horizontal, &text)
    }

    fn block<'a>(&self, env: &mut JNIEnv<'a>, node: &JObject,
                 link: &JObject, flow: &str) -> Result<JObject<'a>> {
        let node_style = style(env, node)?;
        let kind = byte(env, node, "kind")?;
        let tag = byte(env, node, "tag")?;
        let parent = match kind {
            10 => self.span_table(env, &node_style)?,
            6 => self.table(env, node, &node_style)?,
            8 => {
                let nested = has_nested_cell(env, node)?;
                let row = env.call_method(self.host, "newRow", "(Z)Landroid/widget/TableRow;",
                    &[JValue::Bool(u8::from(nested))])?.l()?;
                configure_row(env, self.host, &row, node, self.density)?;
                row
            }
            _ => {
                let mode = if nested_cell(env, node)? { 1 }
                    else if env.get_field(node, "hasPositionedBlocks", "Z")?.z()? { 2 }
                    else { 0 };
                let column = env.call_method(self.host, "newColumn",
                    "(Lorg/smallthingz/blitz/ViewTree$Element;I)Landroid/widget/LinearLayout;",
                    &[JValue::Object(node), JValue::Int(mode)])?.l()?;
                let horizontal = matches!(kind, 3 | 4);
                call(env, &column, "setOrientation", "(I)V", &[JValue::Int(i32::from(!horizontal))])?;
                call(env, &column, "setBaselineAligned", "(Z)V", &[JValue::Bool(0)])?;
                match tag {
                    4 => self.rule(env, &column, &node_style)?,
                    2 | 3 => {
                        let mut text = InlineText::new(env)?;
                        let run = Run::new(env, self.host, node)?;
                        text.append_inline(env, self.host, node, &run, link)?;
                        flush(env, self.host, &column, node, horizontal, &text)?;
                    }
                    _ => self.fill(env, &column, node, &node_style, horizontal, link, flow)?,
                }
                column
            }
        };
        decorate(env, &parent, &node_style, self.density)?;
        Ok(parent)
    }

    fn rule(&self, env: &mut JNIEnv, parent: &JObject, style: &JObject) -> Result<()> {
        let context = context(env, self.host)?;
        let view = env.new_object("android/view/View", "(Landroid/content/Context;)V",
            &[JValue::Object(&context)])?;
        let color = int(env, style, "color")?;
        call(env, &view, "setBackgroundColor", "(I)V", &[JValue::Int(color)])?;
        let params = env.new_object(LINEAR_PARAMS, "(II)V",
            &[JValue::Int(MATCH_PARENT), JValue::Int(px(self.density, 1.0).max(1))])?;
        add_view(env, parent, &view, &params)
    }

    fn span_table<'a>(&self, env: &mut JNIEnv<'a>, table_style: &JObject) -> Result<JObject<'a>> {
        let table = env.call_method(self.host, "newSpanTable",
            "(Lorg/smallthingz/blitz/ViewTree$Style;)Lorg/smallthingz/blitz/SpanTable;",
            &[JValue::Object(table_style)])?.l()?;
        let spans = object(env, self.host, "spans", "Lorg/smallthingz/blitz/ViewTree$Spans;")?;
        let cells = JObjectArray::from(object(env, &spans, "cells", "[Lorg/smallthingz/blitz/ViewTree$Element;")?);
        for i in 0..env.get_array_length(&cells)? {
            env.with_local_frame(32, |env| {
                let cell = env.get_object_array_element(&cells, i)?;
                let content = self.block(env, &cell, &JObject::null(), "")?;
                let cell_style = style(env, &cell)?;
                let direction = i32::from(rtl(env, &cell_style)?);
                call(env, &content, "setLayoutDirection", "(I)V", &[JValue::Int(direction)])?;
                call(env, &content, "setGravity", "(I)V", &[JValue::Int(16)])?;
                call(env, &table, "addCell", "(Landroid/view/ViewGroup;)V", &[JValue::Object(&content)])
            })?;
        }
        Ok(table)
    }

    fn table<'a>(&self, env: &mut JNIEnv<'a>, node: &JObject, style: &JObject) -> Result<JObject<'a>> {
        let plan = object(env, self.host, "windowedTable", "Lorg/smallthingz/blitz/TablePlan;")?;
        let windowed = if plan.is_null() {
            false
        } else {
            let table_node = object(env, &plan, "table", "Lorg/smallthingz/blitz/ViewTree$Element;")?;
            env.is_same_object(node, &table_node)?
        };
        let plan = if windowed { plan } else { JObject::null() };
        let full = float(env, style, "width")? == MATCH_PARENT as f32;
        let table = env.call_method(self.host, "newTable",
            "(Lorg/smallthingz/blitz/TablePlan;Z)Landroid/widget/TableLayout;",
            &[JValue::Object(&plan), JValue::Bool(u8::from(full))])?.l()?;
        configure_table(env, self.host, &table, node, &plan, self.density)?;
        if windowed {
            decorate(env, &table, style, self.density)?;
            env.call_method(self.host, "newViewport",
                "(Lorg/smallthingz/blitz/TableViewport$Reference;Lorg/smallthingz/blitz/TablePlan;)Lorg/smallthingz/blitz/TableViewport;",
                &[JValue::Object(&table), JValue::Object(&plan)])?.l()
        } else {
            Ok(table)
        }
    }
}

pub(crate) fn block_view<'local>(
    env: &mut JNIEnv<'local>, host: &JObject, node: &JObject,
    density: f32, href: &JObject, flow: &str,
) -> Result<JObject<'local>> {
    Mount { host, density }.block(env, node, href, flow)
}

fn finish(env: &mut JNIEnv, result: std::thread::Result<Result<jobject>>) -> jobject {
    match result {
        Ok(Ok(view)) => view,
        _ => {
            if matches!(env.exception_check(), Ok(false)) {
                let _ = env.throw_new("java/lang/IllegalStateException", "Unable to mount native mail layout");
            }
            null_mut()
        }
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024AndroidLayout_block(
    mut env: JNIEnv, host: JObject, node: JObject, link: JObject, flow: JString,
) -> jobject {
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<jobject> {
        let flow: String = env.get_string(&flow)?.into();
        let density = float(&mut env, &host, "density")?;
        block_view(&mut env, &host, &node, density, &link, &flow).map(JObject::into_raw)
    }));
    finish(&mut env, result)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024AndroidLayout_rootParams(
    mut env: JNIEnv, host: JObject, style: JObject,
) -> jobject {
    let result = catch_unwind(AssertUnwindSafe(|| -> Result<jobject> {
        let density = float(&mut env, &host, "density")?;
        let width = dimension(density, float(&mut env, &style, "width")?, MATCH_PARENT);
        let height = dimension(density, float(&mut env, &style, "height")?, WRAP_CONTENT);
        let params = env.new_object(FRAME_PARAMS, "(II)V", &[JValue::Int(width), JValue::Int(height)])?;
        set_margin(&mut env, &params, &style, density)?;
        Ok(params.into_raw())
    }));
    finish(&mut env, result)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024AndroidLayout_layoutWidth(
    _env: JNIEnv,
    _class: jni::objects::JClass,
    viewport_width: i32,
    fixed_css: f32,
    screen_density: f32,
    fit_width: jni::sys::jboolean,
) -> jni::sys::jlong {
    let scaled = f64::from(fixed_css * screen_density);
    let floor = scaled.floor();
    let intrinsic = (floor + if scaled - floor >= 0.5 { 1.0 } else { 0.0 }) as i32;
    let intrinsic = viewport_width.max(intrinsic.min(65535));
    let (width, density) = if fit_width == 0 {
        (intrinsic, screen_density)
    } else if intrinsic > viewport_width && viewport_width > 0 {
        (viewport_width, screen_density * viewport_width as f32 / intrinsic as f32)
    } else {
        (viewport_width, screen_density)
    };
    (i64::from(width) << 32) | i64::from(density.to_bits())
}
