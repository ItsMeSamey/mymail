//! Research-only shape classes; stock view measurement still verifies witnesses.
use std::collections::{HashMap, hash_map::Entry};
use std::fmt::Write;
use std::panic::{AssertUnwindSafe, catch_unwind};
use std::ptr::null_mut;

use jni::JNIEnv;
use jni::errors::Result;
use jni::objects::{JObject, JObjectArray, JString, JValue};
use jni::sys::jintArray;

const ELEMENT: &str = "org/smallthingz/blitz/ViewTree$Element";
const STYLE: &str = "Lorg/smallthingz/blitz/ViewTree$Style;";
const STRING: &str = "Ljava/lang/String;";

struct Witness<'a> {
    paint: JObject<'a>,
    locales: JObject<'a>,
    density: f32,
    font_scale: f32,
    inspected: usize,
    shapes: HashMap<String, String>,
}

fn bits(value: f32) -> i32 {
    if value.is_nan() { 0x7fc0_0000 } else { value.to_bits() as i32 }
}

fn item(key: &mut String, value: &str) {
    let _ = write!(key, "{}:{value}", value.encode_utf16().count());
}

fn string(env: &mut JNIEnv, object: &JObject, field: &str) -> Result<String> {
    let value = JString::from(env.get_field(object, field, STRING)?.l()?);
    Ok(env.get_string(&value)?.into())
}

fn byte(env: &mut JNIEnv, node: &JObject, field: &str) -> Result<i8> {
    env.get_field(node, field, "B")?.b()
}

fn float(env: &mut JNIEnv, node: &JObject, field: &str) -> Result<f32> {
    env.get_field(node, field, "F")?.f()
}

fn children<'a>(env: &mut JNIEnv<'a>, node: &JObject) -> Result<JObjectArray<'a>> {
    Ok(JObjectArray::from(env.get_field(node, "children", "[Ljava/lang/Object;")?.l()?))
}

fn element_key(env: &mut JNIEnv, key: &mut String, node: &JObject, style: &JObject,
               tag: i8, lang: &str, font: &str, format: i16) -> Result<()> {
    let kind = byte(env, node, "kind")?;
    let colspan = byte(env, node, "colspan")?;
    let link = !string(env, node, "href")?.is_empty();
    let _ = write!(key, "({kind},{tag},{colspan},{format},{link},");
    item(key, lang);
    item(key, font);
    for field in ["size", "weight", "lineHeight", "marginLeft", "marginRight", "marginTop",
        "marginBottom", "padLeft", "padRight", "padTop", "padBottom", "width", "height", "border"] {
        let _ = write!(key, "{},", bits(float(env, style, field)?));
    }
    Ok(())
}

impl Witness<'_> {
    fn measure(&self, env: &mut JNIEnv, font: &str, lang: &str, size: i32, weight: i32,
               italic: bool, rtl: bool, text: &str) -> Result<String> {
        env.with_local_frame(24, |env| {
            let font = env.new_string(font)?;
            let base = env.call_static_method("android/graphics/Typeface", "create",
                "(Ljava/lang/String;I)Landroid/graphics/Typeface;",
                &[JValue::Object(&font), JValue::Int(0)])?.l()?;
            let font = env.call_static_method("android/graphics/Typeface", "create",
                "(Landroid/graphics/Typeface;IZ)Landroid/graphics/Typeface;",
                &[JValue::Object(&base), JValue::Int(weight.clamp(1, 1000)),
                  JValue::Bool(u8::from(italic))])?.l()?;
            env.call_method(&self.paint, "setTypeface",
                "(Landroid/graphics/Typeface;)Landroid/graphics/Typeface;",
                &[JValue::Object(&font)])?;
            env.call_method(&self.paint, "setTextSize", "(F)V", &[JValue::Float(size as f32)])?;
            if lang.is_empty() {
                env.call_method(&self.paint, "setTextLocales", "(Landroid/os/LocaleList;)V",
                    &[JValue::Object(&self.locales)])?;
            } else {
                let lang = env.new_string(lang)?;
                let locale = env.call_static_method("java/util/Locale", "forLanguageTag",
                    "(Ljava/lang/String;)Ljava/util/Locale;", &[JValue::Object(&lang)])?.l()?;
                env.call_method(&self.paint, "setTextLocale", "(Ljava/util/Locale;)V",
                    &[JValue::Object(&locale)])?;
            }
            // This path only receives ASCII; bytes are also individual UTF-16 units.
            let length = text.len() as i32;
            let chars = env.new_char_array(length)?;
            let units: Vec<_> = text.bytes().map(u16::from).collect();
            env.set_char_array_region(&chars, 0, &units)?;
            let widths = env.new_float_array(length)?;
            let start = JValue::Int(0);
            let end = JValue::Int(length);
            let chars = JValue::Object(&chars);
            env.call_method(&self.paint, "getTextWidths", "([CII[F)I",
                &[chars, start, end, JValue::Object(&widths)])?;
            let rect = env.new_object("android/graphics/Rect", "()V", &[])?;
            env.call_method(&self.paint, "getTextBounds", "([CIILandroid/graphics/Rect;)V",
                &[chars, start, end, JValue::Object(&rect)])?;
            let run = env.call_method(&self.paint, "getRunAdvance", "([CIIIIZI)F",
                &[chars, start, end, start, end, JValue::Bool(u8::from(rtl)), end])?.f()?;
            let mut signature = format!("{}/", bits(run));
            for (index, field) in ["left", "top", "right", "bottom"].into_iter().enumerate() {
                if index != 0 {
                    signature.push(',');
                }
                let _ = write!(signature, "{}", env.get_field(&rect, field, "I")?.i()?);
            }
            signature.push('/');
            let mut advances = vec![0.0; length as usize];
            env.get_float_array_region(&widths, 0, &mut advances)?;
            for (ch, advance) in text.bytes().zip(advances) {
                let ch = if ch.is_ascii_digit() { '0' } else { char::from(ch) };
                let _ = write!(signature, "{ch}:{},", bits(advance));
            }
            Ok(signature)
        })
    }
}

impl Witness<'_> {
    fn walk(&mut self, env: &mut JNIEnv, key: &mut String, node: &JObject,
            cell_language: &str, runs: &mut usize) -> Result<bool> {
        let tag = byte(env, node, "tag")?;
        if tag == 2 || env.get_field(node, "image", "C")?.c()? != 0
            || !float(env, node, "inlineLinkRadius")?.is_nan()
        {
            return Ok(false);
        }
        let style = env.get_field(node, "style", STYLE)?.l()?;
        let format = env.get_field(&style, "format", "S")?.s()?;
        let font = string(env, &style, "font")?;
        let lang = string(env, node, "lang")?;
        element_key(env, key, node, &style, tag, &lang, &font, format)?;
        if tag == 3 {
            *runs = 0;
        }
        let children = children(env, node)?;
        for index in 0..env.get_array_length(&children)? {
            let valid = env.with_local_frame(24, |env| -> Result<bool> {
                let child = env.get_object_array_element(&children, index)?;
                if !child.is_null() && env.is_instance_of(&child, "java/lang/String")? {
                    let string = JString::from(child);
                    let text: String = env.get_string(&string)?.into();
                    let length = text.encode_utf16().count();
                    *runs += 1;
                    if *runs > 1 || length == 0 || length > 256 || text.starts_with(' ')
                        || text.ends_with(' ') || text.contains("  ")
                    {
                        return Ok(false);
                    }
                    self.inspected += length;
                    if self.inspected > 48 * 1024 || text.bytes().any(|b| b < 32) {
                        return Ok(false);
                    }
                    let shaped = text.bytes().all(|b| b <= 126) && text.bytes().any(|b| b.is_ascii_digit());
                    if shaped {
                        key.push('S');
                        let size = f64::from(float(env, &style, "size")?)
                            * f64::from(self.font_scale) * f64::from(self.density);
                        let floor = size.floor();
                        let rounded = (floor as i64).saturating_add(i64::from(size - floor >= 0.5));
                        let size = (rounded as i32).clamp(1, 1024);
                        let weight = float(env, &style, "weight")? as i32;
                        let italic = format & 1 != 0;
                        let rtl = format & 8 != 0;
                        let mut lookup = String::new();
                        item(&mut lookup, &font);
                        item(&mut lookup, cell_language);
                        let _ = write!(lookup, "{size},{weight},{italic},{rtl}");
                        item(&mut lookup, &text);
                        if let Some(signature) = self.shapes.get(&lookup) {
                            item(key, signature);
                        } else {
                            let signature = self.measure(env, &font, cell_language,
                                size, weight, italic, rtl, &text)?;
                            item(key, &signature);
                            self.shapes.insert(lookup, signature);
                        }
                    } else {
                        key.push('T');
                        item(key, &text);
                    }
                    Ok(true)
                } else if !child.is_null() && env.is_instance_of(&child, ELEMENT)?
                    && matches!(byte(env, &child, "kind")?, 1 | 2)
                {
                    self.walk(env, key, &child, cell_language, runs)
                } else {
                    Ok(false)
                }
            })?;
            if !valid {
                return Ok(false);
            }
        }
        key.push(')');
        Ok(true)
    }

    fn classify(&mut self, env: &mut JNIEnv, rows: &JObject) -> Result<jintArray> {
        let count = env.call_method(rows, "size", "()I", &[])?.i()?;
        let thread = env.call_static_method("java/lang/Thread", "currentThread",
            "()Ljava/lang/Thread;", &[])?.l()?;
        let mut classes = HashMap::new();
        let mut ids = Vec::with_capacity(count as usize);
        for index in 0..count {
            if env.call_method(&thread, "isInterrupted", "()Z", &[])?.z()? {
                return Ok(null_mut());
            }
            let signature = env.with_local_frame(24, |env| -> Result<Option<String>> {
                let mut key = String::new();
                key.push(if index == 0 { 'A' } else if index == count - 1 { 'Z' } else { 'M' });
                let row = env.call_method(rows, "get", "(I)Ljava/lang/Object;",
                    &[JValue::Int(index)])?.l()?;
                let style = env.get_field(&row, "style", STYLE)?.l()?;
                let tag = byte(env, &row, "tag")?;
                let lang = string(env, &row, "lang")?;
                let font = string(env, &style, "font")?;
                let format = env.get_field(&style, "format", "S")?.s()?;
                element_key(env, &mut key, &row, &style, tag, &lang, &font, format)?;
                let cells = children(env, &row)?;
                for cell in 0..env.get_array_length(&cells)? {
                    let valid = env.with_local_frame(24, |env| -> Result<bool> {
                        let cell = env.get_object_array_element(&cells, cell)?;
                        if cell.is_null() || !env.is_instance_of(&cell, ELEMENT)? {
                            return Ok(false);
                        }
                        let lang = string(env, &cell, "lang")?;
                        let mut runs = 0;
                        self.walk(env, &mut key, &cell, &lang, &mut runs)
                    })?;
                    if !valid {
                        return Ok(None);
                    }
                }
                Ok(Some(key))
            })?;
            let Some(signature) = signature else { return Ok(null_mut()); };
            let next = classes.len() as i32;
            let id = match classes.entry(signature) {
                Entry::Occupied(class) => *class.get(),
                Entry::Vacant(class) => {
                    if next >= 32 || (next + 1) * 4 > count {
                        return Ok(null_mut());
                    }
                    *class.insert(next)
                }
            };
            ids.push(id);
        }
        let output = env.new_int_array(count)?;
        env.set_int_array_region(&output, 0, &ids)?;
        Ok(output.into_raw())
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_TableWitnessClasses_classify(
    mut env: JNIEnv, host: JObject, rows: JObject,
) -> jintArray {
    match catch_unwind(AssertUnwindSafe(|| -> Result<jintArray> {
        let mut witness = Witness {
            paint: env.get_field(&host, "paint", "Landroid/graphics/Paint;")?.l()?,
            locales: env.get_field(&host, "locales", "Landroid/os/LocaleList;")?.l()?,
            density: float(&mut env, &host, "density")?,
            font_scale: float(&mut env, &host, "fontScale")?,
            inspected: 0,
            shapes: HashMap::new(),
        };
        witness.classify(&mut env, &rows)
    })) {
        Ok(Ok(ids)) => ids,
        _ => {
            if matches!(env.exception_check(), Ok(false)) {
                let _ = env.throw_new("java/lang/IllegalStateException", "Unable to classify table witnesses");
            }
            null_mut()
        }
    }
}
