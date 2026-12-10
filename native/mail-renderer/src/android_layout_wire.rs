//! Bounded, versioned encoding for optional retained layout records.

use std::panic::{AssertUnwindSafe, catch_unwind, resume_unwind};
use std::ptr::null_mut;

use jni::JNIEnv;
use jni::errors::{Error, Result};
use jni::objects::{JByteArray, JCharArray, JClass, JObject, JValue};
use jni::sys::{jboolean, jbyteArray, jfloat, jint, jlong, jobject};

const VIEW: &str = "org/smallthingz/blitz/EmailHtmlView";
const WIRE: &str = "org/smallthingz/blitz/EmailHtmlView$LayoutWire";
const TREE: &str = "org/smallthingz/blitz/ViewTree";
const STRING: &str = "Ljava/lang/String;";
const VERSION: u32 = 0x4c57_0001;
const KEY: usize = 32;
const HEADER: usize = 4 + KEY + 5 * 4 + 1 + 4 + 4;
const LIMIT: usize = 96 * 1024;
const RECORD_LIMIT: usize = LIMIT + 128;

fn entry<'a, T>(env: &mut JNIEnv<'a>, default: T, action: impl FnOnce(&mut JNIEnv<'a>) -> Result<T>) -> T {
    match catch_unwind(AssertUnwindSafe(|| action(env))) {
        Ok(Ok(value)) => value,
        _ => {
            if matches!(env.exception_check(), Ok(false)) {
                let _ = env.throw_new("java/lang/IllegalStateException", "Layout wire operation failed");
            }
            default
        }
    }
}

struct Viewport {
    width: jint,
    height: jint,
    density: jfloat,
    dark: bool,
}

impl Viewport {
    fn read(env: &mut JNIEnv<'_>, wire: &JObject<'_>) -> Result<Self> {
        Ok(Self {
            width: env.get_field(wire, "width", "I")?.i()?,
            height: env.get_field(wire, "height", "I")?.i()?,
            density: env.get_field(wire, "density", "F")?.f()?,
            dark: env.get_field(wire, "dark", "Z")?.z()?,
        })
    }

    fn valid(&self, font_scale: f32) -> bool {
        self.width > 0 && self.height > 0 && valid_scale(self.density) && valid_scale(font_scale)
    }
}

fn valid_scale(scale: f32) -> bool {
    scale.is_finite() && scale > 0.0
}

fn payload<'a>(env: &mut JNIEnv<'a>, owner: &JObject<'_>) -> Result<(JByteArray<'a>, JObject<'a>)> {
    Ok((
        JByteArray::from(env.get_field(owner, "tree", "[B")?.l()?),
        env.get_field(owner, "paragraphFlow", STRING)?.l()?,
    ))
}

fn new_wire(
    env: &mut JNIEnv<'_>, tree: &JByteArray<'_>, flow: &JObject<'_>, canvas: jint,
    viewport: Viewport, portable: bool,
) -> Result<jobject> {
    env.new_object(WIRE, "([BLjava/lang/String;IIIFZZ)V", &[
        JValue::Object(tree), JValue::Object(flow), JValue::Int(canvas),
        JValue::Int(viewport.width), JValue::Int(viewport.height), JValue::Float(viewport.density),
        JValue::Bool(u8::from(viewport.dark)), JValue::Bool(u8::from(portable)),
    ]).map(JObject::into_raw)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024LayoutWire_prepareNative(
    mut env: JNIEnv<'_>, class: JClass<'_>, html: JObject<'_>,
    width: jint, height: jint, density: jfloat, dark: jboolean,
) -> jobject {
    entry(&mut env, null_mut(), |env| {
        let measured = env.get_static_field(&class, "measuredFont", "Ljava/lang/ThreadLocal;")?.l()?;
        let disabled = env.get_static_field("java/lang/Boolean", "FALSE", "Ljava/lang/Boolean;")?.l()?;
        env.call_method(&measured, "set", "(Ljava/lang/Object;)V", &[JValue::Object(&disabled)])?;
        let resolved = env.call_static_method(
            VIEW, "renderTree", "(Ljava/lang/String;IIFZ)Lorg/smallthingz/blitz/EmailHtmlView$ResolvedTree;",
            &[JValue::Object(&html), JValue::Int(width), JValue::Int(height), JValue::Float(density), JValue::Bool(dark)],
        ).and_then(|value| value.l());
        let result = resolved.and_then(|resolved| {
            let observed = env.call_method(&measured, "get", "()Ljava/lang/Object;", &[])?.l()?;
            Ok((resolved, env.is_same_object(&observed, &disabled)?))
        });
        // ThreadLocal.remove is required even when renderTree threw; restore the original exception.
        let pending = env.exception_occurred()?;
        if !pending.is_null() {
            env.exception_clear()?;
        }
        let removed = env.call_method(&measured, "remove", "()V", &[]);
        if !pending.is_null() {
            if env.exception_check()? {
                env.exception_clear()?;
            }
            env.throw(pending)?;
            return Ok(null_mut());
        }
        removed?;
        let (resolved, portable) = result?;
        let (tree, flow) = payload(env, &resolved)?;
        let canvas = env.call_static_method(
            "org/smallthingz/blitz/ReaderTextContrast", "readerCanvas", "(Ljava/lang/String;)I",
            &[JValue::Object(&html)],
        )?.i()?;
        new_wire(env, &tree, &flow, canvas, Viewport { width, height, density, dark: dark != 0 }, portable)
    })
}

fn charge(env: &mut JNIEnv<'_>, tree: &JByteArray<'_>, flow: &JObject<'_>) -> Result<jlong> {
    Ok(128 + i64::from(env.get_array_length(tree)?)
        + 2 * i64::from(env.call_method(flow, "length", "()I", &[])?.i()?))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024LayoutWire_retainedBytes(
    mut env: JNIEnv<'_>, wire: JObject<'_>,
) -> jlong {
    entry(&mut env, 0, |env| {
        let (tree, flow) = payload(env, &wire)?;
        charge(env, &tree, &flow)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024LayoutWire_matches(
    mut env: JNIEnv<'_>, wire: JObject<'_>, w: jint, h: jint, scale: jfloat, dark: jboolean,
) -> jboolean {
    entry(&mut env, 0, |env| {
        let viewport = Viewport::read(env, &wire)?;
        Ok(u8::from(viewport.width == w && viewport.height == h
            && viewport.density == scale && viewport.dark == (dark != 0)))
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024LayoutWire_decode(
    mut env: JNIEnv<'_>, wire: JObject<'_>,
) -> jobject {
    entry(&mut env, null_mut(), |env| {
        let (tree, flow) = payload(env, &wire)?;
        let canvas = env.get_field(&wire, "canvas", "I")?.i()?;
        let width = env.get_field(&wire, "width", "I")?.i()?;
        env.call_static_method(
            VIEW, "decodeTree", "([BIILjava/lang/String;)Lorg/smallthingz/blitz/EmailHtmlView$Document;",
            &[JValue::Object(&tree), JValue::Int(canvas), JValue::Int(width), JValue::Object(&flow)],
        )?.l().map(JObject::into_raw)
    })
}

fn has_key(env: &JNIEnv<'_>, key: &JByteArray<'_>) -> Result<bool> {
    Ok(!key.is_null() && env.get_array_length(key)? == KEY as i32)
}

fn utf16(env: &mut JNIEnv<'_>, flow: &JObject<'_>) -> Result<Vec<u16>> {
    let chars = JCharArray::from(env.call_method(flow, "toCharArray", "()[C", &[])?.l()?);
    let mut units = vec![0; env.get_array_length(&chars)? as usize];
    env.get_char_array_region(&chars, 0, &mut units)?;
    Ok(units)
}

// Like Java's finally, call end even if the codec operation threw. A pending
// Java exception must be temporarily cleared before calling back into Java.
fn with_zip<T>(
    env: &mut JNIEnv<'_>,
    codec: &JObject<'_>,
    action: impl FnOnce(&mut JNIEnv<'_>) -> Result<T>,
) -> Result<T> {
    let result = catch_unwind(AssertUnwindSafe(|| action(env)));
    let pending = env.exception_occurred()?;
    if !pending.is_null() {
        env.exception_clear()?;
    }
    let ended = env.call_method(codec, "end", "()V", &[]);
    // An exception from finally replaces an earlier exception.
    if env.exception_check()? {
        return Err(Error::JavaException);
    }
    if !pending.is_null() {
        env.throw(pending)?;
        return Err(Error::JavaException);
    }
    ended?;
    match result {
        Ok(result) => result,
        Err(panic) => resume_unwind(panic),
    }
}

fn deflate(env: &mut JNIEnv<'_>, raw: &JByteArray<'_>, record: &JByteArray<'_>) -> Result<jint> {
    let compressor = env.new_object("java/util/zip/Deflater", "(I)V", &[JValue::Int(1)])?; // BEST_SPEED
    with_zip(env, &compressor, |env| {
        env.call_method(&compressor, "setInput", "([B)V", &[JValue::Object(raw)])?;
        env.call_method(&compressor, "finish", "()V", &[])?;
        let capacity = env.get_array_length(record)? - 4;
        let count = env.call_method(&compressor, "deflate", "([BII)I", &[
            JValue::Object(record), JValue::Int(4), JValue::Int(capacity),
        ])?.i()?;
        Ok(if env.call_method(&compressor, "finished", "()Z", &[])?.z()? { count } else { -1 })
    })
}

fn inflate(env: &mut JNIEnv<'_>, record: &JByteArray<'_>, raw: &JByteArray<'_>) -> Result<bool> {
    let decompressor = env.new_object("java/util/zip/Inflater", "()V", &[])?;
    with_zip(env, &decompressor, |env| {
        let result = (|| {
            let count = env.get_array_length(record)? - 4;
            env.call_method(&decompressor, "setInput", "([BII)V", &[
                JValue::Object(record), JValue::Int(4), JValue::Int(count),
            ])?;
            let written = env.call_method(&decompressor, "inflate", "([B)I", &[
                JValue::Object(raw),
            ])?.i()?;
            Ok(written == env.get_array_length(raw)?
                && env.call_method(&decompressor, "finished", "()Z", &[])?.z()?
                && env.call_method(&decompressor, "getRemaining", "()I", &[])?.i()? == 0)
        })();
        if !matches!(result, Err(Error::JavaException)) {
            return result;
        }
        let thrown = env.exception_occurred()?;
        env.exception_clear()?;
        if env.is_instance_of(&thrown, "java/util/zip/DataFormatException")? {
            return Ok(false);
        }
        env.throw(thrown)?;
        Err(Error::JavaException)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024LayoutWire_exportRecord(
    mut env: JNIEnv<'_>, wire: JObject<'_>, binding: JByteArray<'_>, font_scale: jfloat,
) -> jbyteArray {
    entry(&mut env, null_mut(), |env| {
        if !env.get_field(&wire, "portable", "Z")?.z()? || !has_key(env, &binding)? {
            return Ok(null_mut());
        }
        let viewport = Viewport::read(env, &wire)?;
        if !viewport.valid(font_scale) {
            return Ok(null_mut());
        }
        let (tree, flow) = payload(env, &wire)?;
        let bytes = charge(env, &tree, &flow)?;
        if bytes > LIMIT as jlong {
            return Ok(null_mut());
        }
        let canvas = env.get_field(&wire, "canvas", "I")?.i()?;
        let tree = env.convert_byte_array(&tree)?;
        let flow = utf16(env, &flow)?;
        let len = HEADER + flow.len() * 2 + tree.len();
        let mut raw = Vec::with_capacity(len);
        raw.extend_from_slice(&VERSION.to_be_bytes());
        raw.extend_from_slice(&env.convert_byte_array(&binding)?);
        for value in [viewport.width as u32, viewport.height as u32, viewport.density.to_bits(),
            font_scale.to_bits(), canvas as u32]
        {
            raw.extend_from_slice(&value.to_be_bytes());
        }
        raw.push(u8::from(viewport.dark));
        raw.extend_from_slice(&(flow.len() as u32).to_be_bytes());
        for unit in flow {
            raw.extend_from_slice(&unit.to_be_bytes());
        }
        raw.extend_from_slice(&(tree.len() as u32).to_be_bytes());
        raw.extend_from_slice(&tree);
        let capacity = RECORD_LIMIT.min(len + 128);
        let raw = env.byte_array_from_slice(&raw)?;
        let packed = env.new_byte_array(capacity as i32)?;
        let n = deflate(env, &raw, &packed)?;
        if n < 0 || n as usize > capacity - 4 {
            return Ok(null_mut());
        }
        let prefix = (len as u32).to_be_bytes().map(|byte| byte as i8);
        env.set_byte_array_region(&packed, 0, &prefix)?;
        let output = env.call_static_method(
            "java/util/Arrays", "copyOf", "([BI)[B",
            &[JValue::Object(&packed), JValue::Int(4 + n)],
        )?.l()?;
        Ok(JByteArray::from(output).into_raw())
    })
}

fn word(bytes: &[u8], offset: usize) -> u32 {
    // Callers bound the header or payload before reading fixed offsets.
    u32::from_be_bytes(bytes[offset..offset + 4].try_into().unwrap())
}

struct Record<'a> {
    canvas: jint,
    flow: &'a [u8],
    tree: &'a [u8],
}

fn parse_record<'a>(raw: &'a [u8], key: &[u8], viewport: &Viewport, font_scale: f32) -> Option<Record<'a>> {
    if raw.len() < HEADER || word(raw, 0) != VERSION || &raw[4..36] != key
        || word(raw, 36) as jint != viewport.width || word(raw, 40) as jint != viewport.height
        || f32::from_bits(word(raw, 44)) != viewport.density
        || f32::from_bits(word(raw, 48)) != font_scale
        || raw[56] != u8::from(viewport.dark)
    {
        return None;
    }
    // Unsigned conversion rejects negative encoded lengths through the same upper bound.
    let chars = word(raw, 57) as usize;
    if chars > (raw.len() - HEADER) / 2 {
        return None;
    }
    let flow_end = 61 + chars * 2;
    let tree = &raw[flow_end + 4..];
    if tree.is_empty() || word(raw, flow_end) as usize != tree.len() || 128 + chars * 2 + tree.len() > LIMIT {
        return None;
    }
    Some(Record { canvas: word(raw, 52) as jint, flow: &raw[61..flow_end], tree })
}

fn valid_tree(env: &mut JNIEnv<'_>, tree: &JByteArray<'_>, canvas: jint) -> Result<bool> {
    let result = env.call_static_method(
        TREE, "read", "([BI)Lorg/smallthingz/blitz/ViewTree;", &[JValue::Object(tree), JValue::Int(canvas)],
    );
    if !matches!(&result, Err(jni::errors::Error::JavaException)) {
        return result.map(|_| true);
    }
    let thrown = env.exception_occurred()?;
    env.exception_clear()?;
    if env.is_instance_of(&thrown, "java/io/IOException")? || env.is_instance_of(&thrown, "java/lang/LinkageError")? {
        return Ok(false);
    }
    env.throw(thrown)?;
    Err(jni::errors::Error::JavaException)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_smallthingz_blitz_EmailHtmlView_00024LayoutWire_importRecordNative(
    mut env: JNIEnv<'_>, _: JClass<'_>, record: JByteArray<'_>, binding: JByteArray<'_>,
    width: jint, height: jint, density: jfloat, font_scale: jfloat, dark: jboolean,
) -> jobject {
    entry(&mut env, null_mut(), |env| {
        let viewport = Viewport { width, height, density, dark: dark != 0 };
        if record.is_null() || !has_key(env, &binding)? || !viewport.valid(font_scale) {
            return Ok(null_mut());
        }
        let record_len = env.get_array_length(&record)? as usize;
        if !(5..=RECORD_LIMIT).contains(&record_len) {
            return Ok(null_mut());
        }
        let mut prefix = [0i8; 4];
        env.get_byte_array_region(&record, 0, &mut prefix)?;
        let len = u32::from_be_bytes(prefix.map(|b| b as u8)) as usize;
        if !(HEADER..=LIMIT).contains(&len) {
            return Ok(null_mut());
        }
        let raw = env.new_byte_array(len as i32)?;
        if !inflate(env, &record, &raw)? {
            return Ok(null_mut());
        }
        let raw = env.convert_byte_array(&raw)?;
        let key = env.convert_byte_array(&binding)?;
        let Some(parsed) = parse_record(&raw, &key, &viewport, font_scale) else {
            return Ok(null_mut());
        };
        let tree = env.byte_array_from_slice(parsed.tree)?;
        if !valid_tree(env, &tree, parsed.canvas)? {
            return Ok(null_mut());
        }
        let flow: Vec<u16> = parsed.flow.chunks_exact(2)
            .map(|bytes| u16::from_be_bytes([bytes[0], bytes[1]])).collect();
        let chars = env.new_char_array(flow.len() as i32)?;
        env.set_char_array_region(&chars, 0, &flow)?;
        // String(char[]) is lossless for isolated surrogates, unlike a UTF-8 round trip.
        let flow = env.new_object("java/lang/String", "([C)V", &[JValue::Object(&chars)])?;
        new_wire(env, &tree, &flow, parsed.canvas, viewport, true)
    })
}
