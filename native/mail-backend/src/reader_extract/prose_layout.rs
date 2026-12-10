//! Conservative layout and contrast annotations for the sanitized reader DOM.
extern crate std;

use self::std::sync::LazyLock;
use super::body_paint::is_block_spacing;
use super::paragraph_flow::{
    is_font_family, is_line_height, is_text_style, FLOW_INLINE_TAGS, MAX_PROSE_NODES,
    VERTICAL_PADDING_LENGTH, ZERO_LENGTH,
};
pub(super) use super::paragraph_flow::BODY_MARGIN_ATTRIBUTES;
use alloc::{format, string::String, vec::Vec};
use html5ever::{ns, Attribute, QualName};
use markup5ever_rcdom::{Handle, NodeData};
use regex::Regex;

pub(super) const READER_GUTTER: &str = "var(--smallthings-email-reader-prose-gutter, 0px)";
const FLOW_TEXT_BLOCKS: &[&str] = &["p", "div", "pre", "h1", "h2", "h3", "h4", "h5", "h6"];
const FLOW_IMAGE_ATTRIBUTES: &[&str] = &["src", "alt", "title", "width", "height"];
const EXTRA_PROSE_TAGS: &[&str] = &[
    "body", "blockquote", "ul", "ol", "li", "kbd", "samp", "var", "tt", "cite", "q", "strike",
];
const CANVAS_TEXT_TAGS: &[&str] = &["body", "p", "br", "span", "strong", "b", "em", "i"];

static ZERO_MARGIN: LazyLock<Regex> = LazyLock::new(|| Regex::new(&format!(
    r"(?i-u:\Amargin(?:-left|-right|-top|-bottom|-inline(?:-start|-end)?|-block(?:-start|-end)?)?[\x09-\x0D ]*:[\x09-\x0D ]*{ZERO_LENGTH}(?:[\x09-\x0D ]+{ZERO_LENGTH}){{0,3}}\z)",
)).expect("zero margin grammar"));
// These expressions are built once, with the same length grammar as paragraph-flow proof.
static VERTICAL_PADDING_RESET: LazyLock<Regex> = LazyLock::new(|| Regex::new(&format!(
    r"(?i-u:\Apadding[\x09-\x0D ]*:[\x09-\x0D ]*({v})[\x09-\x0D ]+{z}(?:[\x09-\x0D ]+({v})(?:[\x09-\x0D ]+{z})?)?\z)",
    v=VERTICAL_PADDING_LENGTH, z=ZERO_LENGTH,
)).expect("vertical padding grammar"));
static ZERO_PADDING: LazyLock<Regex> = LazyLock::new(|| Regex::new(&format!(
    concat!(r"(?i-u:\A(?:padding[\x09-\x0D ]*:[\x09-\x0D ]*{z}(?:[\x09-\x0D ]+{z}){{0,3}}",
        r"|padding-(?:inline|block)[\x09-\x0D ]*:[\x09-\x0D ]*{z}(?:[\x09-\x0D ]+{z})?",
        r"|padding-(?:left|right|top|bottom|(?:inline|block)-(?:start|end))[\x09-\x0D ]*:[\x09-\x0D ]*{z})\z)"),
    z=ZERO_LENGTH,
)).expect("zero padding grammar"));
static CANVAS_ALIGNMENT: LazyLock<Regex> = LazyLock::new(|| Regex::new(
    r"(?i-u:\A[\x09-\x0D ]*text-align[\x09-\x0D ]*:[\x09-\x0D ]*(?:left|right|start|end|center)[\x09-\x0D ]*;?[\x09-\x0D ]*\z)",
).expect("canvas alignment grammar"));
static ZERO_PADDING_LENGTH: LazyLock<Regex> = LazyLock::new(||
    Regex::new(&format!(r"\A{ZERO_LENGTH}\z")).expect("zero padding length grammar"));
static FOREGROUND: LazyLock<Regex> = LazyLock::new(|| Regex::new(
    r"(?i-u:(?:^|;)[\x09-\x0D ]*(?:color|all|-webkit-text-fill-color)[\x09-\x0D ]*:)",
).expect("foreground grammar"));
static BACKGROUND: LazyLock<Regex> = LazyLock::new(|| Regex::new(
    r"(?i-u:(?:^|;)[\x09-\x0D ]*background(?:-color)?[\x09-\x0D ]*:[\x09-\x0D ]*)([^;]+)",
).expect("background grammar"));

fn tag(node: &Handle) -> Option<&str> {
    if let NodeData::Element { name, .. } = &node.data { Some(name.local.as_ref()) } else { None }
}

fn read_attr<T>(node: &Handle, key: &str, use_value: impl FnOnce(Option<&str>) -> T) -> T {
    if let NodeData::Element { attrs, .. } = &node.data {
        let attrs = attrs.borrow();
        use_value(attrs.iter().find(|a| a.name.ns == ns!() && a.name.local.as_ref() == key)
            .map(|a| a.value.as_ref()))
    } else {
        use_value(None)
    }
}

fn has_attr(node: &Handle, key: &str) -> bool {
    read_attr(node, key, |value| value.is_some())
}

fn set_attr(node: &Handle, key: &str, value: &str) {
    if let NodeData::Element { attrs, .. } = &node.data {
        let mut attrs = attrs.borrow_mut();
        if let Some(attr) = attrs.iter_mut().find(|a| a.name.ns == ns!() && a.name.local.as_ref() == key) {
            attr.value = value.into();
        } else {
            attrs.push(Attribute { name: QualName::new(None, ns!(), key.into()), value: value.into() });
        }
    }
}

/// Preorder traversal with a depth-sized worklist, including non-elements in
/// the proof budget. No DOM children change during annotation.
fn walk(root: &Handle, mut visit: impl FnMut(&Handle, usize) -> bool) -> bool {
    if !visit(root, 0) { return false; }
    let mut stack = Vec::new();
    stack.push((root.clone(), 0usize));
    while let Some((parent, next)) = stack.last_mut() {
        let child = parent.children.borrow().get(*next).cloned();
        if let Some(child) = child {
            *next += 1;
            if !visit(&child, stack.len()) { return false; }
            if !child.children.borrow().is_empty() { stack.push((child, 0)); }
        } else {
            stack.pop();
        }
    }
    true
}

pub(super) fn mark_solid_backgrounds(body: &Handle, identify_reader_prose: bool, look_for_paper: bool) -> bool {
    let mut simple_prose = identify_reader_prose;
    let mut has_paper = false;
    let mut protected_depth = None;
    walk(body, |node, depth| {
        let Some(name) = tag(node) else { return true; };
        simple_prose = simple_prose && is_prose_element(node);
        let ink = read_attr(node, "style", |style| {
            let style = style.unwrap_or_default();
            let inline_background = contains_ascii_ignore_case(style, "background");
            if look_for_paper && !has_paper {
                has_paper = has_attr(node, "bgcolor") || (utf16_at_most(style, 512) && inline_background);
            }
            if protected_depth.is_some_and(|parent| depth > parent) { return None; }
            protected_depth = None;
            if name == "a" || has_attr(node, "text") || has_attr(node, "color") ||
                style.bytes().any(|b| b"'\"\\/(){}".contains(&b)) || FOREGROUND.is_match(style)
            {
                protected_depth = Some(depth);
                return None;
            }
            if has_attr(node, "background") { return None; }
            if inline_background {
                let mut declarations = BACKGROUND.captures_iter(style);
                let paint = declarations.next()?;
                if declarations.next().is_some() { return None; }
                contrast_ink(paint.get(1)?.as_str().trim_matches(kotlin_whitespace))
            } else {
                read_attr(node, "bgcolor", |paint| contrast_ink(paint.unwrap_or_default()))
            }
        });
        if let Some(ink) = ink { set_attr(node, "data-email-reader-ink", ink); }
        true
    });
    if simple_prose { mark_reader_prose(body); }
    has_paper
}

pub(super) fn mark_bounded_prose(body: &Handle, paired_canvas: bool) {
    let mut expose_canvas = paired_canvas;
    let mut found_text = false;
    let mut remaining = MAX_PROSE_NODES;
    if walk(body, |node, _| {
        if remaining == 0 { return false; }
        remaining -= 1;
        if let Some(name) = tag(node) {
            if !is_prose_element(node) { return false; }
            expose_canvas = expose_canvas && CANVAS_TEXT_TAGS.contains(&name) &&
                !has_attr(node, "color") && !has_attr(node, "text") &&
                read_attr(node, "style", |v| v.is_none_or(|style| CANVAS_ALIGNMENT.is_match(style)));
        } else if expose_canvas && !found_text {
            if let NodeData::Text { contents } = &node.data {
                // Non-BMP characters are not whitespace, so this prefix predicate
                // is equivalent to the original UTF-16 prefix predicate.
                found_text = contents.borrow().chars().take(64).any(|c| !kotlin_whitespace(c));
            }
        }
        true
    }) {
        mark_reader_prose(body);
        if expose_canvas && found_text { set_attr(body, "data-email-reader-prose-canvas", ""); }
    }
}

/// Inset simple text blocks but leave top-level image siblings alone.
pub(super) fn mark_image_flow_paragraphs(body: &Handle) {
    let mut has_image = false;
    let mut remaining = MAX_PROSE_NODES;
    if walk(body, |node, depth| {
        if remaining == 0 { return false; }
        remaining -= 1;
        if let NodeData::Text { contents } = &node.data {
            let text = contents.borrow();
            return depth != 1 || (utf16_at_most(&text, 128) && text.bytes().all(|c|
                matches!(c, b' ' | b'\t' | b'\n' | b'\x0c' | b'\r')));
        }
        let NodeData::Element { attrs, .. } = &node.data else { return false; };
        let Some(name) = tag(node) else { return false; };
        if depth == 1 && name == "img" {
            has_image = true;
            return attrs.borrow().iter().all(|a| a.name.ns == ns!() &&
                FLOW_IMAGE_ATTRIBUTES.contains(&a.name.local.as_ref()));
        }
        (match depth {
            0 => true,
            1 => FLOW_TEXT_BLOCKS.contains(&name),
            _ => FLOW_INLINE_TAGS.contains(&name),
        }) && is_prose_element(node)
    }) && has_image {
        for child in body.children.borrow().iter() {
            if tag(child).is_some_and(|name| FLOW_TEXT_BLOCKS.contains(&name)) {
                mark_reader_prose(child);
            }
        }
    }
}

fn is_prose_element(node: &Handle) -> bool {
    tag(node).is_some_and(|tag| FLOW_INLINE_TAGS.contains(&tag) ||
        FLOW_TEXT_BLOCKS.contains(&tag) || EXTRA_PROSE_TAGS.contains(&tag)) &&
        !has_attr(node, "background") && !has_attr(node, "bgcolor") &&
        read_attr(node, "style", |style| style.is_none_or(is_prose_style))
}

pub(super) fn mark_simple_paper_prose_gutter(
    surface: &Handle, declarations: &str, paint_comes_from_stylesheet: bool,
) {
    let mut has_horizontal_reset = false;
    let mut rewritten = String::new();
    for (index, original) in declarations.split(';').enumerate() {
        if index != 0 { rewritten.push(';'); }
        let declaration = original.trim_matches(kotlin_whitespace);
        let (property, value) = declaration.split_once(':').unwrap_or((declaration, ""));
        let property = property.trim_end_matches(kotlin_whitespace).to_ascii_lowercase();
        match property.as_str() {
            "padding" => {
                let mut lengths = value.trim_matches(kotlin_whitespace)
                    .split(java_regex_whitespace).filter(|part| !part.is_empty());
                let Some(top) = lengths.next() else { return; };
                let right = lengths.next().unwrap_or(top);
                let bottom = lengths.next().unwrap_or(top);
                let left = lengths.next().unwrap_or(right);
                if !ZERO_PADDING_LENGTH.is_match(right) || !ZERO_PADDING_LENGTH.is_match(left) { return; }
                has_horizontal_reset = true;
                rewritten.push_str(&format!("padding: {top} {READER_GUTTER} {bottom}"));
            }
            "padding-left" | "padding-right" => {
                if zero_padding_property(declaration).is_none() { return; }
                has_horizontal_reset = true;
                rewritten.push_str(&format!("{property}: {READER_GUTTER}"));
            }
            _ => rewritten.push_str(original),
        }
    }
    set_attr(surface, "data-email-reader-prose", "");
    if has_horizontal_reset {
        if paint_comes_from_stylesheet {
            set_attr(surface, "style", &format!("padding-inline: {READER_GUTTER}"));
        } else {
            set_attr(surface, "style", &rewritten);
        }
    }
}

pub(super) fn mark_reader_prose(element: &Handle) {
    set_attr(element, "data-email-reader-prose", "");
    let style = read_attr(element, "style", |existing| {
        let existing = existing.filter(|value| contains_ascii_ignore_case(value, "padding"))?;
        let mut rewritten = String::with_capacity(existing.len());
        for (index, original) in existing.split(';').enumerate() {
            if index != 0 { rewritten.push(';'); }
            let declaration = original.trim_matches(kotlin_whitespace);
            match zero_padding_property(declaration).as_deref() {
                Some("padding") => rewritten.push_str(&format!("padding: 0 {READER_GUTTER}")),
                Some(property @ ("padding-left" | "padding-right" | "padding-inline" |
                    "padding-inline-start" | "padding-inline-end")) => {
                    rewritten.push_str(&format!("{property}: {READER_GUTTER}"));
                }
                _ => {
                    if let Some(reset) = VERTICAL_PADDING_RESET.captures(declaration) {
                        let top = &reset[1];
                        let bottom = reset.get(2).map_or(top, |value| value.as_str());
                        rewritten.push_str(&format!("padding: {top} {READER_GUTTER} {bottom}"));
                    } else {
                        rewritten.push_str(original);
                    }
                }
            }
        }
        Some(rewritten)
    });
    if let Some(style) = style { set_attr(element, "style", &style); }
}

pub(super) fn is_zero_html_margin(value: &str) -> bool {
    utf16_at_most(value, 16) && {
        let digits = value.trim_matches(kotlin_whitespace);
        !digits.is_empty() && digits.bytes().all(|b| b == b'0')
    }
}

fn is_prose_style(style: &str) -> bool {
    utf16_at_most(style, 256) && style.split(';').all(|value| {
        let declaration = value.trim_matches(kotlin_whitespace);
        declaration.is_empty() || is_text_style(declaration) || is_font_family(declaration) ||
            is_line_height(declaration) || ZERO_MARGIN.is_match(declaration) ||
            is_block_spacing(declaration) || ZERO_PADDING.is_match(declaration) ||
            VERTICAL_PADDING_RESET.is_match(declaration)
    })
}

fn zero_padding_property(declaration: &str) -> Option<String> {
    if !ZERO_PADDING.is_match(declaration) { return None; }
    let (property, _) = declaration.split_once(':')?;
    Some(property.trim_end_matches(kotlin_whitespace).to_ascii_lowercase())
}

fn contrast_ink(value: &str) -> Option<&'static str> {
    if value.eq_ignore_ascii_case("white") { return Some("black"); }
    if value.eq_ignore_ascii_case("black") { return Some("white"); }
    let hex = value.strip_prefix('#')?.as_bytes();
    let mut channels = [0.0; 3];
    for (i, channel) in channels.iter_mut().enumerate() {
        let digit = |index: usize| char::from(hex[index]).to_digit(16);
        let rgb = match hex.len() {
            3 => digit(i)? * 17,
            6 => digit(i * 2)? * 16 + digit(i * 2 + 1)?,
            _ => return None,
        };
        let srgb = f64::from(rgb) / 255.0;
        *channel = if srgb <= 0.04045 {
            srgb / 12.92
        } else {
            self::std::primitive::f64::powf((srgb + 0.055) / 1.055, 2.4)
        };
    }
    let luminance = 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2];
    Some(if (luminance + 0.05) / 0.05 >= 1.05 / (luminance + 0.05) { "black" } else { "white" })
}

fn utf16_at_most(value: &str, limit: usize) -> bool {
    value.encode_utf16().take(limit + 1).count() <= limit
}

fn contains_ascii_ignore_case(value: &str, needle: &str) -> bool {
    value.as_bytes().windows(needle.len()).any(|part| part.eq_ignore_ascii_case(needle.as_bytes()))
}

fn kotlin_whitespace(c: char) -> bool {
    (c.is_whitespace() && c != '\u{85}') || ('\u{1c}'..='\u{1f}').contains(&c)
}

fn java_regex_whitespace(c: char) -> bool {
    matches!(c, ' ' | '\t' | '\n' | '\u{b}' | '\u{c}' | '\r')
}
