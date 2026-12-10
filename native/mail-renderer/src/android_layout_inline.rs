//! Inline projection; Android supplies text shaping, interaction and graphics.
use crate::android_layout::px;
use jni::JNIEnv;
use jni::errors::Result;
use jni::objects::{AutoLocal, GlobalRef, JObject, JObjectArray, JString, JValue};

const ELEMENT: &str = "org/smallthingz/blitz/ViewTree$Element";
const STYLE: &str = "Lorg/smallthingz/blitz/ViewTree$Style;";
const STRING: &str = "Ljava/lang/String;";
const BUILDER: &str = "android/text/SpannableStringBuilder";

type Obj<'a> = JObject<'a>;

fn obj<'a>(env: &mut JNIEnv<'a>, node: &Obj, name: &str, sig: &str) -> Result<Obj<'a>> {
    env.get_field(node, name, sig)?.l()
}
fn f(env: &mut JNIEnv, node: &Obj, name: &str) -> Result<f32> { env.get_field(node, name, "F")?.f() }
fn i(env: &mut JNIEnv, node: &Obj, name: &str) -> Result<i32> { env.get_field(node, name, "I")?.i() }
fn b(env: &mut JNIEnv, node: &Obj, name: &str) -> Result<i8> { env.get_field(node, name, "B")?.b() }
fn s(env: &mut JNIEnv, node: &Obj, name: &str) -> Result<i16> { env.get_field(node, name, "S")?.s() }

fn string(env: &mut JNIEnv, object: &Obj) -> Result<String> {
    let value = JString::from(env.new_local_ref(object)?);
    let text: String = env.get_string(&value)?.into();
    env.delete_local_ref(value)?;
    Ok(text)
}
fn nonempty(env: &mut JNIEnv, object: &Obj) -> Result<bool> {
    Ok(!object.is_null() && !env.call_method(object, "isEmpty", "()Z", &[])?.z()?)
}
fn array<'a>(env: &mut JNIEnv<'a>, node: &Obj) -> Result<JObjectArray<'a>> {
    obj(env, node, "children", "[Ljava/lang/Object;").map(Into::into)
}
fn call(env: &mut JNIEnv, node: &Obj, method: &str, sig: &str, args: &[JValue]) -> Result<()> {
    env.call_method(node, method, sig, args)?.v()
}
fn ints(env: &mut JNIEnv, node: &Obj, method: &str, values: [i32; 4]) -> Result<()> {
    call(env, node, method, "(IIII)V", &values.map(JValue::Int))
}
fn font_px(density: f32, scale: f32, css: f32) -> i32 {
    px(density, f64::from(css) * f64::from(scale)).clamp(1, 1024)
}

pub(super) struct Run<'a> {
    style: Obj<'a>,
    font: Obj<'a>,
    size: i32,
    color: i32,
    background: i32,
    underline: bool,
    strike: bool,
    space: i16,
    density: f32,
    scale: f32,
}
impl<'a> Run<'a> {
    pub(super) fn new(env: &mut JNIEnv<'a>, owner: &Obj, node: &Obj) -> Result<Self> {
        Self::from(env, owner, node, None, false)
    }
    fn from(env: &mut JNIEnv<'a>, owner: &Obj, node: &Obj, parent: Option<&Run<'_>>, own: bool) -> Result<Self> {
        let style = obj(env, node, "style", STYLE)?;
        let family = obj(env, &style, "font", STRING)?;
        let weight = (f(env, &style, "weight")? as i32).clamp(1, 1000);
        let format = s(env, &style, "format")?;
        let (density, scale) = match parent {
            Some(p) => (p.density, p.scale),
            None => (f(env, owner, "density")?, f(env, owner, "fontScale")?),
        };
        let normal = env.call_static_method("android/graphics/Typeface", "create",
            "(Ljava/lang/String;I)Landroid/graphics/Typeface;",
            &[JValue::Object(&family), JValue::Int(0)])?.l()?;
        let font = env.call_static_method("android/graphics/Typeface", "create",
            "(Landroid/graphics/Typeface;IZ)Landroid/graphics/Typeface;",
            &[JValue::Object(&normal), JValue::Int(weight), JValue::Bool(u8::from(format & 1 != 0))])?.l()?;
        env.delete_local_ref(family)?;
        env.delete_local_ref(normal)?;
        let size = font_px(density, scale, f(env, &style, "size")?);
        let color = i(env, node, "textColor")?;
        let fill = i(env, &style, "background")?;
        let background = if own { 0 } else if fill == 0 { parent.map_or(0, |p| p.background) } else { fill };
        Ok(Self { style, font, size, color, background, density, scale,
            underline: format & 2 != 0 || parent.is_some_and(|p| p.underline),
            strike: format & 4 != 0 || parent.is_some_and(|p| p.strike), space: format >> 7 })
    }
}
struct Slot {
    node: GlobalRef,
    start: i32,
    end: i32,
}
pub(super) struct InlineText<'a> {
    value: AutoLocal<'a, Obj<'a>>,
    length: i32, // Java UTF-16 code units, not bytes or scalars.
    pending_space: bool,
    end_newline: bool,
    has_links: bool,
    visible: bool,
    slots: Vec<Slot>,
}
impl<'a> InlineText<'a> {
    pub(super) fn new(env: &mut JNIEnv<'a>) -> Result<Self> {
        let value = env.new_object(BUILDER, "()V", &[])?;
        Ok(Self { value: env.auto_local(value), length: 0,
            pending_space: false, end_newline: false, has_links: false, visible: false, slots: Vec::new() })
    }
    pub(super) fn is_empty(&self, _env: &mut JNIEnv) -> Result<bool> { Ok(self.length == 0) }
    fn push(&mut self, env: &mut JNIEnv, text: &str) -> Result<()> {
        let data = env.new_string(text)?;
        let result = env.call_method(&*self.value, "append",
            "(Ljava/lang/CharSequence;)Landroid/text/SpannableStringBuilder;", &[JValue::Object(&data)])?.l()?;
        env.delete_local_ref(result)?;
        env.delete_local_ref(data)?;
        self.length += text.encode_utf16().count() as i32;
        self.end_newline = text.ends_with('\n');
        self.visible = true;
        Ok(())
    }
    fn span(&self, env: &mut JNIEnv, span: &Obj, start: i32) -> Result<()> {
        call(env, &*self.value, "setSpan", "(Ljava/lang/Object;III)V",
            &[JValue::Object(span), JValue::Int(start), JValue::Int(self.length), JValue::Int(33)])
    }

    pub(super) fn styled_literal(&mut self, env: &mut JNIEnv, owner: &Obj, text: &str, run: &Run, href: &Obj) -> Result<()> {
        if text.is_empty() { return Ok(()); }
        env.with_local_frame(16, |env| {
            let start = self.length;
            self.push(env, text)?;
            let font = env.new_object("android/text/style/TypefaceSpan",
                "(Landroid/graphics/Typeface;)V", &[JValue::Object(&run.font)])?;
            self.span(env, &font, start)?;
            for (class, value) in [
                ("android/text/style/AbsoluteSizeSpan", run.size),
                ("android/text/style/ForegroundColorSpan", run.color),
                ("android/text/style/BackgroundColorSpan", run.background),
            ] {
                if class.ends_with("BackgroundColorSpan") && value == 0 { continue; }
                let span = env.new_object(class, "(I)V", &[JValue::Int(value)])?;
                self.span(env, &span, start)?;
            }
            for (class, active) in [("android/text/style/UnderlineSpan", run.underline),
                ("android/text/style/StrikethroughSpan", run.strike)] {
                if !active { continue; }
                let span = env.new_object(class, "()V", &[])?;
                self.span(env, &span, start)?;
            }
            if !href.is_null() {
                let span = link_span(env, owner, href)?;
                self.span(env, &span, start)?;
                self.has_links = true;
            }
            Ok(())
        })
    }

    fn append(&mut self, env: &mut JNIEnv, owner: &Obj, raw: &str, run: &Run, href: &Obj) -> Result<()> {
        let mut normalized = String::with_capacity(raw.len());
        for ch in raw.chars() {
            let previous = if normalized.is_empty() { self.length > 0 && !self.end_newline }
                else { !normalized.ends_with('\n') };
            match (run.space, ch) {
                (1 | 3, _) => {
                    if self.pending_space && previous { normalized.push(' '); }
                    self.pending_space = false;
                    normalized.push(if ch == '\n' && run.space == 3 { ' ' } else { ch });
                }
                (2, '\n') => {
                    self.pending_space = false;
                    normalized.push('\n');
                }
                (_, ' ' | '\n' | '\r' | '\t' | '\x0c') => self.pending_space = previous,
                (_, _) => {
                    if self.pending_space { normalized.push(' '); }
                    self.pending_space = false;
                    normalized.push(ch);
                }
            }
        }
        self.styled_literal(env, owner, &normalized, run, href)
    }

    pub(super) fn append_inline(&mut self, env: &mut JNIEnv, owner: &Obj, item: &Obj, inherited: &Run, href: &Obj) -> Result<()> {
        env.with_local_frame(24, |env| {
            if item.is_null() { return Ok(()); }
            if env.is_instance_of(item, "java/lang/String")? {
                let raw = string(env, item)?;
                return self.append(env, owner, &raw, inherited, href);
            }
            if !env.is_instance_of(item, ELEMENT)? { return Ok(()); }
            let style = obj(env, item, "style", STYLE)?;
            let new_run;
            let run = if env.is_same_object(&style, &inherited.style)? && i(env, item, "textColor")? == inherited.color {
                inherited
            } else {
                new_run = Run::from(env, owner, item, Some(inherited), false)?;
                &new_run
            };
            let tag = b(env, item, "tag")?;
            let target;
            let href = if tag == 1 {
                target = obj(env, item, "href", STRING)?;
                if nonempty(env, &target)? { &target } else { href }
            } else { href };
            if tag == 3 {
                self.pending_space = false;
                self.push(env, "\n")?;
            } else if tag == 2 {
                let alt = obj(env, item, "alt", STRING)?;
                let alt = string(env, &alt)?;
                let image = env.get_field(item, "image", "C")?.c()?;
                if image != 0 && f(env, &style, "width")? != 0.0 && f(env, &style, "height")? != 0.0 {
                    if self.pending_space {
                        self.styled_literal(env, owner, " ", run, href)?;
                        self.pending_space = false;
                    }
                    let start = self.length;
                    let visible = self.visible;
                    self.append(env, owner, &alt, run, href)?;
                    if self.length == start {
                        self.styled_literal(env, owner, "\u{200b}", run, href)?;
                        self.visible = visible;
                    }
                    self.slots.push(Slot { node: env.new_global_ref(item)?, start, end: self.length });
                } else {
                    self.append(env, owner, &alt, run, href)?;
                }
            } else {
                self.append_children(env, owner, item, run, href)?;
            }
            Ok(())
        })
    }

    fn append_children(&mut self, env: &mut JNIEnv, owner: &Obj, node: &Obj, run: &Run, href: &Obj) -> Result<()> {
        let children = array(env, node)?;
        for index in 0..env.get_array_length(&children)? {
            let child = env.get_object_array_element(&children, index)?;
            self.append_inline(env, owner, &child, run, href)?;
            env.delete_local_ref(child)?;
        }
        env.delete_local_ref(children)
    }

    pub(super) fn text_view<'j>(&self, env: &mut JNIEnv<'j>, owner: &Obj, node: &Obj, base: &Run) -> Result<Obj<'j>> {
        env.with_local_frame_returning_local(24, |env| {
            let view = env.call_method(owner, "newMessageTextView", "()Landroid/widget/TextView;", &[])?.l()?;
            call(env, &view, "setTextSize", "(IF)V", &[JValue::Int(0), JValue::Float(base.size as f32)])?;
            call(env, &view, "setTypeface", "(Landroid/graphics/Typeface;)V", &[JValue::Object(&base.font)])?;
            call(env, &view, "setTextColor", "(I)V", &[JValue::Int(base.color)])?;
            call(env, &view, "setIncludeFontPadding", "(Z)V", &[JValue::Bool(0)])?;
            let line = f(env, &base.style, "lineHeight")?;
            if !line.is_nan() {
                call(env, &view, "setLineHeight", "(I)V", &[JValue::Int(font_px(base.density, base.scale, line))])?;
            }
            let format = s(env, &base.style, "format")?;
            call(env, &view, "setTextDirection", "(I)V", &[JValue::Int(if format & 8 != 0 { 4 } else { 1 })])?;
            let language = obj(env, node, "lang", STRING)?;
            if nonempty(env, &language)? {
                let locale = env.call_static_method("java/util/Locale", "forLanguageTag",
                    "(Ljava/lang/String;)Ljava/util/Locale;", &[JValue::Object(&language)])?.l()?;
                call(env, &view, "setTextLocale", "(Ljava/util/Locale;)V", &[JValue::Object(&locale)])?;
            }
            match (format >> 4) & 7 {
                4 => call(env, &view, "setJustificationMode", "(I)V", &[JValue::Int(1)])?,
                align => {
                    let gravity = match align { 1 => 1, 2 => 3, 3 => 5, 5 => 0x800005, _ => 0x800003 };
                    call(env, &view, "setGravity", "(I)V", &[JValue::Int(gravity)])?;
                }
            }
            call(env, &view, "setTextIsSelectable", "(Z)V", &[JValue::Bool(1)])?;
            if self.has_links {
                let method = env.call_static_method("android/text/method/LinkMovementMethod", "getInstance",
                    "()Landroid/text/method/MovementMethod;", &[])?.l()?;
                call(env, &view, "setMovementMethod", "(Landroid/text/method/MovementMethod;)V", &[JValue::Object(&method)])?;
            }
            let spannable = env.get_static_field("android/widget/TextView$BufferType", "SPANNABLE",
                "Landroid/widget/TextView$BufferType;")?.l()?;
            call(env, &view, "setText", "(Ljava/lang/CharSequence;Landroid/widget/TextView$BufferType;)V",
                &[JValue::Object(&*self.value), JValue::Object(&spannable)])?;
            if !self.slots.is_empty() && !self.visible {
                call(env, &view, "setVisibility", "(I)V", &[JValue::Int(8)])?;
            }
            for slot in &self.slots {
                call(env, owner, "addImageSlot",
                    "(Lorg/smallthingz/blitz/ViewTree$Element;IILandroid/widget/TextView;)V",
                    &[JValue::Object(slot.node.as_obj()), JValue::Int(slot.start), JValue::Int(slot.end), JValue::Object(&view)])?;
            }
            Ok(view)
        })
    }
}

fn link_span<'a>(env: &mut JNIEnv<'a>, owner: &Obj, href: &Obj) -> Result<Obj<'a>> {
    env.call_method(owner, "newMessageLinkSpan",
        "(Ljava/lang/String;)Lorg/smallthingz/blitz/EmailHtmlView$MessageLinkSpan;",
        &[JValue::Object(href)])?.l()
}

fn inline_only(env: &mut JNIEnv, node: &Obj, ordinary: bool) -> Result<bool> {
    env.with_local_frame(8, |env| {
        let children = array(env, node)?;
        for index in 0..env.get_array_length(&children)? {
            let child = env.get_object_array_element(&children, index)?;
            if !child.is_null() && env.is_instance_of(&child, ELEMENT)? {
                let tag = b(env, &child, "tag")?;
                let kind = b(env, &child, "kind")?;
                let accepted = if ordinary { matches!(tag, 0 | 1 | 3) && f(env, &child, "inlineLinkRadius")?.is_nan() }
                    else { tag == 0 };
                if !matches!(kind, 1 | 2) || !accepted || !inline_only(env, &child, ordinary)? {
                    return Ok(false);
                }
            }
            env.delete_local_ref(child)?;
        }
        Ok(true)
    })
}

fn padding(env: &mut JNIEnv, style: &Obj, density: f32) -> Result<[i32; 4]> {
    Ok([
        px(density, f64::from(f(env, style, "padLeft")?)),
        px(density, f64::from(f(env, style, "padTop")?)),
        px(density, f64::from(f(env, style, "padRight")?)),
        px(density, f64::from(f(env, style, "padBottom")?)),
    ])
}
fn add_view(env: &mut JNIEnv, parent: &Obj, view: &Obj, params: &Obj) -> Result<()> {
    call(env, parent, "addView", "(Landroid/view/View;Landroid/view/ViewGroup$LayoutParams;)V",
        &[JValue::Object(view), JValue::Object(params)])
}

pub(super) fn add_plain_paragraph(env: &mut JNIEnv, owner: &Obj, parent: &Obj, node: &Obj, params: &Obj, paint: i32) -> Result<bool> {
    env.with_local_frame(20, |env| {
        let style = obj(env, node, "style", STYLE)?;
        let background = i(env, &style, "background")?;
        if b(env, node, "kind")? != 0 || b(env, node, "tag")? != 0
            || !f(env, &style, "width")?.is_nan() || !f(env, &style, "height")?.is_nan()
            || f(env, &style, "border")? != 0.0 || (background != 0 && background != paint)
            || !inline_only(env, node, true)?
        {
            return Ok(false);
        }
        let mut text = InlineText::new(env)?;
        let run = Run::new(env, owner, node)?;
        text.append_children(env, owner, node, &run, &JObject::null())?;
        if text.length == 0 { return Ok(false); }
        for (field, pad) in ["leftMargin", "topMargin", "rightMargin", "bottomMargin"]
            .into_iter().zip(padding(env, &style, run.density)?) {
            let value = i(env, params, field)?.wrapping_add(pad);
            env.set_field(params, field, "I", JValue::Int(value))?;
        }
        let view = text.text_view(env, owner, node, &run)?;
        add_view(env, parent, &view, params)?;
        Ok(true)
    })
}

pub(super) fn add_standalone_link(env: &mut JNIEnv, owner: &Obj, box_view: &Obj, parent: &Obj, link: &Obj) -> Result<bool> {
    env.with_local_frame(24, |env| {
        let radius = f(env, link, "inlineLinkRadius")?;
        let style = obj(env, link, "style", STYLE)?;
        let background = i(env, &style, "background")?;
        let border_css = f(env, &style, "border")?;
        if radius.is_nan() || !f(env, &style, "width")?.is_nan() || !f(env, &style, "height")?.is_nan() {
            return Ok(false);
        }
        if background as u32 >> 24 == 0 && border_css == 0.0
            && f(env, &style, "padLeft")? == 0.0 && f(env, &style, "padRight")? == 0.0
            && f(env, &style, "padTop")? == 0.0 && f(env, &style, "padBottom")? == 0.0
        {
            return Ok(false);
        }
        if !inline_only(env, link, false)? { return Ok(false); }
        let run = Run::from(env, owner, link, None, true)?;
        let mut text = InlineText::new(env)?;
        text.append_children(env, owner, link, &run, &JObject::null())?;
        if !text.visible || text.length == 0 { return Ok(false); }
        let href = obj(env, link, "href", STRING)?;
        let action = link_span(env, owner, &href)?;
        text.span(env, &action, 0)?;
        let label = text.text_view(env, owner, link, &run)?;
        call(env, owner, "bindStandaloneClick",
            "(Landroid/widget/TextView;Lorg/smallthingz/blitz/EmailHtmlView$MessageLinkSpan;)V",
            &[JValue::Object(&label), JValue::Object(&action)])?;
        call(env, &label, "setFocusable", "(Z)V", &[JValue::Bool(1)])?;
        let surface = env.new_object("android/graphics/drawable/GradientDrawable", "()V", &[])?;
        call(env, &surface, "setColor", "(I)V", &[JValue::Int(background)])?;
        call(env, &surface, "setCornerRadius", "(F)V", &[JValue::Float(radius * run.density)])?;
        let border = px(run.density, f64::from(border_css));
        if border > 0 {
            let color = i(env, &style, "borderColor")?;
            call(env, &surface, "setStroke", "(II)V", &[JValue::Int(border), JValue::Int(color)])?;
        }
        call(env, &label, "setBackground", "(Landroid/graphics/drawable/Drawable;)V", &[JValue::Object(&surface)])?;
        let pad = padding(env, &style, run.density)?.map(|p| p + border);
        ints(env, &label, "setPadding", pad)?;
        let params = env.new_object("android/widget/LinearLayout$LayoutParams", "(II)V",
            &[JValue::Int(-2), JValue::Int(-2)])?;
        let mut margins = [0; 4];
        for (value, field) in margins.iter_mut().zip(["marginLeft", "marginTop", "marginRight", "marginBottom"]) {
            *value = px(run.density, f64::from(f(env, &style, field)?));
        }
        ints(env, &params, "setMargins", margins)?;
        let parent_style = obj(env, parent, "style", STYLE)?;
        let format = s(env, &parent_style, "format")?;
        let align = (format >> 4) & 7;
        let rtl = format & 8 != 0;
        let gravity = if align == 1 { 1 } else if align == 3 || (align == 5 && !rtl)
            || (align != 2 && align != 5 && rtl) { 5 } else { 3 };
        env.set_field(&params, "gravity", "I", JValue::Int(gravity))?;
        add_view(env, box_view, &label, &params)?;
        Ok(true)
    })
}
