//! Bounded Android projection decoder. Java classes are presentation carriers only.
use std::ops::Range;

use crate::android_reader_contrast::{foreground, over};

const INVALID: &str = "Invalid native mail projection";
const ALL_STYLE: u32 = (1 << 19) - 1;
const FONTS: [&str; 5] = ["sans-serif", "serif", "monospace", "cursive", "fantasy"];

type WireText = Range<usize>;
type Parse<T> = Result<T, &'static str>;

#[derive(Clone, Default)]
struct Style {
    font: usize,
    format: i16,
    fields: [u32; 17],
}

struct Element {
    tag: u8,
    kind: u8,
    colspan: u8,
    placement: u8,
    track: i8,
    table_align: u8,
    positioned: bool,
    radius: f32,
    image: u16,
    lang: WireText,
    alt: WireText,
    href: WireText,
    style: usize,
    color: u32,
    children: Vec<Child>,
    cell: Option<usize>,
}

enum Child {
    Text(WireText),
    Element(Element),
}

struct Spans {
    rows: u8,
    columns: u8,
    gap_x: f32,
    gap_y: f32,
    places: Vec<u8>,
}

struct Parser<'a> {
    bytes: &'a [u8],
    pos: usize,
    limit: usize,
    remaining: usize,
    version: u8,
    fonts: Vec<WireText>,
    sorted_images: Vec<WireText>,
    ids: Vec<u16>,
    images: Vec<WireText>,
    widths: [f32; 65],
    spans: Option<Spans>,
    styles: Vec<Style>,
    interactive: i32,
}

impl Parser<'_> {
    fn take(&mut self, n: usize) -> Parse<WireText> {
        if n > self.limit - self.pos {
            return Err(INVALID);
        }
        let start = self.pos;
        self.pos += n;
        Ok(start..self.pos)
    }

    fn u8(&mut self) -> Parse<u8> {
        let r = self.take(1)?;
        Ok(self.bytes[r.start])
    }

    fn u16(&mut self) -> Parse<u16> {
        let r = self.take(2)?;
        Ok(u16::from_be_bytes(self.bytes[r].try_into().unwrap()))
    }

    fn word(&mut self) -> Parse<u32> {
        let r = self.take(4)?;
        Ok(u32::from_be_bytes(self.bytes[r].try_into().unwrap()))
    }

    fn string(&mut self) -> Parse<WireText> {
        let size = self.word()? as i32;
        self.take(usize::try_from(size).map_err(|_| INVALID)?)
    }

    fn dictionary(&mut self) -> Parse<Vec<WireText>> {
        let count = self.u16()? as usize;
        if count > self.remaining || count > (self.limit - self.pos) / 4 {
            return Err(INVALID);
        }
        (0..count).map(|_| self.string()).collect()
    }

    fn image(&mut self) -> Parse<u16> {
        let id = self.u16()? as usize;
        if id == 0 || id >= self.ids.len() {
            return Err(INVALID);
        }
        if self.ids[id] == 0 {
            self.ids[id] = self.images.len() as u16;
            self.images.push(self.sorted_images[id - 1].clone());
        }
        Ok(self.ids[id])
    }

    fn style(&mut self, parent: Option<usize>) -> Parse<usize> {
        let mut mask = 0;
        for shift in [0, 7, 14] {
            let bits = self.u8()?;
            mask |= u32::from(bits & 127) << shift;
            if bits >= 128 {
                continue;
            }
            if mask > ALL_STYLE || (parent.is_none() && mask != ALL_STYLE) {
                return Err(INVALID);
            }
            if mask == 0 {
                return parent.ok_or(INVALID);
            }
            let mut style = parent.map(|id| self.styles[id].clone()).unwrap_or_default();
            if mask & (1 << 18) != 0 {
                style.font = self.u16()? as usize;
                if style.font >= FONTS.len() + self.fonts.len() {
                    return Err(INVALID);
                }
            }
            if mask & (1 << 17) != 0 {
                style.format = self.u16()? as i16;
            }
            if style.format & !511 != 0 || (style.format >> 4) & 7 > 5 {
                return Err(INVALID);
            }
            for (bit, field) in style.fields.iter_mut().enumerate() {
                if mask & (1 << bit) != 0 {
                    *field = self.word()?;
                }
            }
            let id = self.styles.len();
            self.styles.push(style);
            return Ok(id);
        }
        Err(INVALID)
    }

    fn spans(&mut self) -> Parse<Spans> {
        let rows = self.u8()?;
        let columns = self.u8()?;
        let count = self.u16()? as usize;
        let gap_x = f32::from_bits(self.word()?);
        let gap_y = f32::from_bits(self.word()?);
        if !(1..=64).contains(&rows) || !(1..=32).contains(&columns) || !(1..=256).contains(&count)
            || !(0.0..=32.0).contains(&gap_x) || !(0.0..=32.0).contains(&gap_y)
        {
            return Err(INVALID);
        }
        let mut occupied = [0u32; 64];
        let mut places = Vec::with_capacity(count * 3);
        let mut spanning = false;
        for _ in 0..count {
            let row = self.u8()?;
            let col = self.u8()?;
            let height = self.u8()?;
            if row >= rows || col >= columns || height == 0 || height > rows - row {
                return Err(INVALID);
            }
            let mask = 1 << col;
            for entry in &mut occupied[row as usize..(row + height) as usize] {
                if *entry & mask != 0 {
                    return Err(INVALID);
                }
                *entry |= mask;
            }
            places.extend([row, col, height]);
            spanning |= height > 1;
        }
        if !spanning {
            return Err(INVALID);
        }
        Ok(Spans { rows, columns, gap_x, gap_y, places })
    }

    fn node(&mut self, record: u8, depth: usize, parent: Option<usize>, previous: Option<usize>, backdrop: u32) -> Parse<Element> {
        if record & 128 == 0 || self.remaining == 0 || depth > 64 {
            return Err(INVALID);
        }
        self.remaining -= 1;
        let tag = (record >> 4) & 7;
        let kind = record & 15;
        let attrs = self.u8()?;
        if tag > 5 || kind > 10 {
            return Err(INVALID);
        }
        if kind == 10 {
            if self.version != 3 || self.spans.is_some() || tag != 0 {
                return Err(INVALID);
            }
            self.spans = Some(self.spans()?);
        }
        if matches!(kind, 8 | 9) {
            self.interactive += 1;
        }
        let lang = if attrs & 1 != 0 { self.string()? } else { 0..0 };
        let image = if attrs & 2 != 0 { self.image()? } else { 0 };
        let alt = if attrs & 4 != 0 { self.string()? } else { 0..0 };
        let href = if attrs & 8 != 0 { self.string()? } else { 0..0 };
        let colspan = if attrs & 16 != 0 { self.u8()? } else { 1 };
        if !(1..=32).contains(&colspan) {
            return Err(INVALID);
        }
        let radius = if attrs & 64 != 0 {
            let v = f32::from_bits(self.word()?);
            if kind != 1 || tag != 1 || href.is_empty() || !(0.0..=65535.0).contains(&v) {
                return Err(INVALID);
            }
            v
        } else {
            f32::NAN
        };
        let mut placement = if attrs & 128 != 0 { self.u8()? } else { 0 };
        let mut track = -1;
        let mut table_align = 0;
        if attrs & 128 != 0 {
            match (tag, kind) {
                (0, 6) if (65..=67).contains(&placement) => {
                    table_align = placement - 64;
                    placement = 0;
                }
                (2, 1) if (32..=63).contains(&placement) && image != 0 && !alt.is_empty() => {
                    track = (placement - 32) as i8;
                    placement = 0;
                }
                (2, 0) if (1..=3).contains(&(placement & 3)) && (placement >> 2) & 3 <= 2 && placement <= 31 => {}
                _ => return Err(INVALID),
            }
        }
        let style = if attrs & 32 != 0 { previous.ok_or(INVALID)? } else { self.style(parent)? };
        let fields = self.styles[style].fields;
        let width = f32::from_bits(fields[14]);
        if (table_align != 0 || placement & 3 != 0) && !(width > 0.0 && width <= 65535.0) {
            return Err(INVALID);
        }
        let painted = if backdrop == 0 { 0 } else { over(fields[1], backdrop) };
        let color = if f32::from_bits(fields[3]) > 0.0 { foreground(fields[0], painted) } else { fields[0] };
        let count = self.u16()? as usize;
        if count > self.remaining || (count > 0 && depth == 64) {
            return Err(INVALID);
        }
        let mut children = Vec::with_capacity(count.min(16));
        let mut sibling = None;
        let mut child_width = 0.0;
        let mut positioned = false;
        for _ in 0..count {
            let child = self.u8()?;
            if child == 1 {
                self.remaining = self.remaining.checked_sub(1).ok_or(INVALID)?;
                children.push(Child::Text(self.string()?));
            } else {
                let el = self.node(child, depth + 1, Some(style), sibling, painted)?;
                sibling = Some(el.style);
                positioned |= el.table_align != 0 || el.placement & 3 != 0;
                let next = self.widths[depth + 1];
                child_width = if matches!(kind, 3 | 4 | 8) { child_width + next } else { java_max(child_width, next) };
                children.push(Child::Element(el));
            }
        }
        let f = |i: usize| f32::from_bits(fields[i]);
        let declared = if width > 0.0 { width } else { 0.0 };
        let occupied = java_max(declared, child_width + f(10) + f(12) + 2.0 * f(16));
        let outer = java_max(0.0, occupied + f(6) + f(8));
        self.widths[depth] = if outer.is_nan() { outer } else { outer.min(65535.0) };
        Ok(Element { tag, kind, colspan, placement, track, table_align, positioned, radius, image, lang,
            alt, href, style, color, children, cell: None })
    }
}

fn java_max(a: f32, b: f32) -> f32 {
    if a.is_nan() { a } else if b.is_nan() { b } else if a == 0.0 && b == 0.0 { f32::from_bits(a.to_bits() & b.to_bits()) } else { a.max(b) }
}

fn bind_rows(node: &mut Element, bytes: &[u8], places: &[u8], row: &mut usize, index: &mut usize) -> Parse<()> {
    for child in &mut node.children {
        let el = match child {
            Child::Text(r) if bytes[r.clone()].iter().all(|&b| b <= 32) => continue,
            Child::Text(_) => return Err(INVALID),
            Child::Element(el) => el,
        };
        if el.kind == 7 && node.kind == 10 {
            bind_rows(el, bytes, places, row, index)?;
        } else if el.kind == 8 {
            let mut col = None;
            for item in &mut el.children {
                let cell = match item {
                    Child::Text(r) if bytes[r.clone()].iter().all(|&b| b <= 32) => continue,
                    Child::Text(_) => return Err(INVALID),
                    Child::Element(cell) => cell,
                };
                let place = places.get(3 * *index..3 * *index + 3).ok_or(INVALID)?;
                if cell.kind != 9 || cell.colspan != 1 || usize::from(place[0]) != *row
                    || col.is_some_and(|previous| place[1] <= previous)
                    || cell.children.iter().any(|c| !matches!(c, Child::Text(_)))
                {
                    return Err(INVALID);
                }
                col = Some(place[1]);
                cell.cell = Some(*index);
                *index += 1;
            }
            if col.is_none() {
                return Err(INVALID);
            }
            *row += 1;
        } else {
            return Err(INVALID);
        }
    }
    Ok(())
}

fn parse(bytes: &[u8], canvas: i32) -> Parse<(Parser<'_>, Option<Element>)> {
    let mut p = Parser {
        bytes, pos: 0, limit: bytes.len(), remaining: 10_000, version: 0, fonts: Vec::new(),
        sorted_images: Vec::new(), ids: Vec::new(), images: vec![0..0], widths: [0.0; 65],
        spans: None, styles: Vec::new(), interactive: 0,
    };
    p.version = p.u8()?;
    if !matches!(p.version, 2 | 3) {
        return Err(INVALID);
    }
    let trailer = usize::try_from(p.word()? as i32).map_err(|_| INVALID)?;
    if trailer <= p.pos || trailer > p.limit {
        return Err(INVALID);
    }
    let root = p.pos;
    p.pos = trailer;
    p.fonts = p.dictionary()?;
    p.sorted_images = p.dictionary()?;
    if p.pos != p.limit {
        return Err(INVALID);
    }
    p.ids.resize(p.sorted_images.len() + 1, 0);
    p.pos = root;
    p.limit = trailer;
    let record = p.u8()?;
    let mut body = if record == 0 { None } else { Some(p.node(record, 0, None, None, canvas as u32)?) };
    if p.pos != p.limit || p.images.len() != p.ids.len() || (p.version == 3 && p.spans.is_none()) {
        return Err(INVALID);
    }
    if let Some(spans) = &p.spans {
        let table = body.as_mut().and_then(|el| el.children.iter_mut().find_map(|child| match child {
            Child::Element(el) if el.kind == 10 => Some(el),
            _ => None,
        })).ok_or(INVALID)?;
        let (mut row, mut index) = (0, 0);
        bind_rows(table, bytes, &spans.places, &mut row, &mut index)?;
        if row != usize::from(spans.rows) || index * 3 != spans.places.len() {
            return Err(INVALID);
        }
    }
    Ok((p, body))
}

#[cfg(target_os = "android")]
pub(super) use materialize::read_bytes;

#[cfg(target_os = "android")]
mod materialize {
    use super::*;
    use std::panic::{AssertUnwindSafe, catch_unwind};
    use std::ptr::null_mut;

    use jni::JNIEnv;
    use jni::errors::Result as JniResult;
    use jni::objects::{JByteArray, JClass, JObject, JObjectArray, JValue};
    use jni::sys::{jint, jobject};

    const TREE: &str = "org/smallthingz/blitz/ViewTree";
    const ELEMENT: &str = "org/smallthingz/blitz/ViewTree$Element";
    const STYLE: &str = "org/smallthingz/blitz/ViewTree$Style";
    const SPANS: &str = "org/smallthingz/blitz/ViewTree$Spans";
    const STRING: &str = "java/lang/String";
    const OBJECT: &str = "java/lang/Object";

    struct Java<'a, 'local> {
        bytes: &'a [u8],
        utf8: JObject<'local>,
        empty_text: JObject<'local>,
        empty_children: JObjectArray<'local>,
        styles: JObjectArray<'local>,
        cells: JObjectArray<'local>,
    }

    impl Java<'_, '_> {
        fn text<'local>(&self, env: &mut JNIEnv<'local>, text: &WireText) -> JniResult<JObject<'local>> {
            if text.is_empty() {
                return env.new_local_ref(&self.empty_text);
            }
            match std::str::from_utf8(&self.bytes[text.clone()]) {
                Ok(valid) => env.new_string(valid).map(Into::into),
                // Use Android's exact malformed-input replacement rules for compatibility.
                Err(_) => {
                    // Only malformed text needs a byte[]; use the exact parsed snapshot.
                    let part = env.byte_array_from_slice(&self.bytes[text.clone()])?;
                    let value = env.new_object(
                        STRING, "([BLjava/nio/charset/Charset;)V",
                        &[JValue::Object(&part), JValue::Object(&self.utf8)],
                    )?;
                    env.delete_local_ref(part)?;
                    Ok(value)
                }
            }
        }

        fn style(&self, env: &mut JNIEnv, style: &Style, id: usize, fonts: &JObjectArray) -> JniResult<()> {
            env.with_local_frame(8, |env| {
                let font = env.get_object_array_element(fonts, style.font as i32)?;
                let mut args = [JValue::Float(0.0); 19];
                args[0] = JValue::Object(&font);
                args[1] = JValue::Short(style.format);
                for (i, &field) in style.fields.iter().enumerate() {
                    args[i + 2] = if i < 3 { JValue::Int(field as i32) } else { JValue::Float(f32::from_bits(field)) };
                }
                let obj = env.new_object(STYLE, "(Ljava/lang/String;SIIIFFFFFFFFFFFFFF)V", &args)?;
                env.set_object_array_element(&self.styles, id as i32, obj)
            })
        }

        fn element(&self, env: &mut JNIEnv, node: &Element, into: &JObjectArray, index: i32) -> JniResult<()> {
            env.with_local_frame(16, |env| {
                let children = if node.children.is_empty() {
                    JObjectArray::from(env.new_local_ref(&self.empty_children)?)
                } else {
                    env.new_object_array(node.children.len() as i32, OBJECT, JObject::null())?
                };
                for (i, child) in node.children.iter().enumerate() {
                    match child {
                        Child::Text(text) => {
                            let text = self.text(env, text)?;
                            env.set_object_array_element(&children, i as i32, &text)?;
                            env.delete_local_ref(text)?;
                        }
                        Child::Element(el) => self.element(env, el, &children, i as i32)?,
                    }
                }
                let style = env.get_object_array_element(&self.styles, node.style as i32)?;
                let lang = self.text(env, &node.lang)?;
                let alt = self.text(env, &node.alt)?;
                let href = self.text(env, &node.href)?;
                let obj = env.new_object(
                    ELEMENT,
                    concat!("(BBBBBBBZZFCLjava/lang/String;Ljava/lang/String;Ljava/lang/String;",
                            "Lorg/smallthingz/blitz/ViewTree$Style;I[Ljava/lang/Object;)V"),
                    &[JValue::Byte(node.tag as i8), JValue::Byte(node.kind as i8), JValue::Byte(node.colspan as i8),
                      JValue::Byte((node.placement & 3) as i8), JValue::Byte(((node.placement >> 2) & 3) as i8),
                      JValue::Byte(node.track), JValue::Byte(node.table_align as i8),
                      JValue::Bool(u8::from(node.placement & 16 != 0)), JValue::Bool(u8::from(node.positioned)),
                      JValue::Float(node.radius), JValue::Char(node.image), JValue::Object(&lang),
                      JValue::Object(&alt), JValue::Object(&href), JValue::Object(&style),
                      JValue::Int(node.color as i32), JValue::Object(&children)],
                )?;
                if let Some(cell) = node.cell {
                    env.set_object_array_element(&self.cells, cell as i32, &obj)?;
                }
                env.set_object_array_element(into, index, obj)
            })
        }
    }

    #[unsafe(no_mangle)]
    pub extern "system" fn Java_org_smallthingz_blitz_ViewTree_read<'local>(
        mut env: JNIEnv<'local>,
        _: JClass<'local>,
        wire: JByteArray<'local>,
        canvas: jint,
    ) -> jobject {
        let result = catch_unwind(AssertUnwindSafe(|| -> Parse<jobject> {
            let bytes = env.convert_byte_array(&wire).map_err(|_| INVALID)?;
            read_bytes(&mut env, &bytes, canvas)
                .map(JObject::into_raw)
                .map_err(|_| INVALID)
        }));
        if let Ok(Ok(tree)) = result {
            return tree;
        }
        if matches!(env.exception_check(), Ok(false)) {
            let _ = env.throw_new("java/io/IOException", INVALID);
        }
        null_mut()
    }

    pub(crate) fn read_bytes<'local>(
        env: &mut JNIEnv<'local>, bytes: &[u8], canvas: jint,
    ) -> JniResult<JObject<'local>> {
        let result = catch_unwind(AssertUnwindSafe(|| {
            let (p, body) = parse(bytes, canvas)?;
            env.with_local_frame_returning_local(24, |env| build(env, p, body))
                .map_err(|_| INVALID)
        }));
        if let Ok(Ok(tree)) = result {
            return Ok(tree);
        }
        if !env.exception_check()? {
            env.throw_new("java/io/IOException", INVALID)?;
        }
        Err(jni::errors::Error::JavaException)
    }

    fn build<'local>(
        env: &mut JNIEnv<'local>,
        p: Parser<'_>,
        body: Option<Element>,
    ) -> JniResult<JObject<'local>> {
        let java = Java {
            bytes: p.bytes,
            utf8: env.get_static_field("java/nio/charset/StandardCharsets", "UTF_8", "Ljava/nio/charset/Charset;")?.l()?,
            empty_text: env.new_string("")?.into(),
            empty_children: env.new_object_array(0, OBJECT, JObject::null())?,
            styles: env.new_object_array(p.styles.len() as i32, STYLE, JObject::null())?,
            cells: env.new_object_array(p.spans.as_ref().map_or(0, |span| span.places.len() / 3) as i32, ELEMENT, JObject::null())?,
        };
        let fonts = env.new_object_array((FONTS.len() + p.fonts.len()) as i32, STRING, JObject::null())?;
        for (i, name) in FONTS.iter().enumerate() {
            let text = env.new_string(*name)?;
            env.set_object_array_element(&fonts, i as i32, &text)?;
            env.delete_local_ref(text)?;
        }
        for (i, name) in p.fonts.iter().enumerate() {
            let text = java.text(env, name)?;
            env.set_object_array_element(&fonts, (i + FONTS.len()) as i32, &text)?;
            env.delete_local_ref(text)?;
        }
        for (i, style) in p.styles.iter().enumerate() {
            java.style(env, style, i, &fonts)?;
        }
        let images = env.new_object_array(p.images.len() as i32, STRING, JObject::null())?;
        for (i, name) in p.images.iter().enumerate() {
            let text = java.text(env, name)?;
            env.set_object_array_element(&images, i as i32, &text)?;
            env.delete_local_ref(text)?;
        }
        let body_slot = env.new_object_array(1, ELEMENT, JObject::null())?;
        if let Some(body) = &body {
            java.element(env, body, &body_slot, 0)?;
        }
        let body = env.get_object_array_element(&body_slot, 0)?;
        let spans = if let Some(span) = p.spans {
            let places = env.byte_array_from_slice(&span.places)?;
            env.new_object(SPANS, "(II[BFF[Lorg/smallthingz/blitz/ViewTree$Element;)V",
                &[JValue::Int(i32::from(span.rows)), JValue::Int(i32::from(span.columns)),
                  JValue::Object(&places), JValue::Float(span.gap_x), JValue::Float(span.gap_y),
                  JValue::Object(&java.cells)])?
        } else {
            JObject::null()
        };
        let widths = env.new_float_array(65)?;
        env.set_float_array_region(&widths, 0, &p.widths)?;
        env.new_object(TREE, concat!("(Lorg/smallthingz/blitz/ViewTree$Element;",
            "ILorg/smallthingz/blitz/ViewTree$Spans;[F[Ljava/lang/String;I)V"),
            &[JValue::Object(&body), JValue::Int(i32::from(p.version)), JValue::Object(&spans),
              JValue::Object(&widths), JValue::Object(&images), JValue::Int(p.interactive)])
    }
}

#[cfg(test)]
#[path = "../tests/support/projection.rs"]
mod projection;
