//! Bounded proofs for reader annotations, without altering sender CSS.
extern crate std;

use alloc::{string::{String, ToString}, vec::Vec};
use markup5ever_rcdom::{Handle, NodeData};
use regex::Regex;
use self::std::{rc::Rc, sync::LazyLock};

pub(super) const CSS_WHITESPACE: &str = " \t\r\n\x0c";
pub(super) const MAX_LAYOUT_STYLESHEETS: usize = 16;
const MAX_LAYOUT_CSS_CHARS: usize = 8192;

pub(super) struct Stylesheet {
    pub(super) css: String,
    pub(super) in_head: bool,
    pub(super) attribute_count: usize,
    pub(super) media: Option<String>,
}

impl Stylesheet {
    pub(super) fn plain_head(&self) -> bool {
        self.in_head && self.attribute_count == 0
    }

    pub(super) fn permits_prose_spacing(&self) -> bool {
        self.in_head && match self.attribute_count {
            0 => contains_only_css_comments_and_whitespace(&self.css)
                || paragraph_block_declarations(&self.css).is_some(),
            1 => self.media.as_deref().is_some_and(|media| {
                media.trim_matches(css_whitespace).eq_ignore_ascii_case("screen")
                    && contains_only_css_comments_and_whitespace(&self.css)
            }),
            _ => false,
        }
    }
}

/// Count the original UTF-16 budget before parsing any rules.
pub(super) fn bounded_stylesheets(stylesheets: &[Handle], head: &Handle) -> Option<Vec<Stylesheet>> {
    if stylesheets.len() > MAX_LAYOUT_STYLESHEETS {
        return None;
    }
    let mut remaining = MAX_LAYOUT_CSS_CHARS;
    let mut sources = Vec::with_capacity(stylesheets.len());
    for stylesheet in stylesheets {
        let children = stylesheet.children.borrow();
        let NodeData::Element { attrs, .. } = &stylesheet.data else { return None; };
        let css = match children.as_slice() {
            [] => String::new(),
            [child] => {
                let NodeData::Text { contents } = &child.data else { return None; };
                let contents = contents.borrow();
                if contents.len() > remaining * 3 {
                    return None;
                }
                remaining = remaining.checked_sub(contents.encode_utf16().count())?;
                contents.to_string()
            }
            _ => return None,
        };
        let attrs = attrs.borrow();
        let media = if attrs.len() == 1 {
            let attr = &attrs[0];
            (attr.name.ns.is_empty() && attr.name.local.as_ref() == "media" && attr.value.len() <= 64)
                .then(|| attr.value.to_string())
        } else {
            None
        };
        let parent = stylesheet.parent.take();
        let in_head = parent.as_ref().and_then(|weak| weak.upgrade())
            .is_some_and(|parent| Rc::ptr_eq(&parent, head));
        stylesheet.parent.set(parent);
        sources.push(Stylesheet { css, in_head, attribute_count: attrs.len(), media });
    }
    Some(sources)
}

fn css_whitespace(ch: char) -> bool {
    CSS_WHITESPACE.contains(ch)
}

fn source_whitespace(ch: char) -> bool {
    (ch.is_whitespace() && ch != '\u{85}') || ('\u{1c}'..='\u{1f}').contains(&ch)
}

fn source_trim(text: &str) -> &str {
    text.trim_matches(source_whitespace)
}

// Java regex case folding and whitespace are ASCII-only here.
macro_rules! ws {
    () => { r"[\x09-\x0D ]" };
}
macro_rules! zero_length {
    () => { r"(?:0+(?:\.0+)?|\.0+)(?:px|em|rem|%)?" };
}
macro_rules! vertical_length {
    () => { concat!(r"(?:", zero_length!(), r"|(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)(?:px|em|rem|%))") };
}
macro_rules! layout_length {
    () => { r"(?:auto|[+-]?(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)(?:px|em|rem|%)?)" };
}
macro_rules! pattern {
    ($name:ident, $($part:expr),+ $(,)?) => {
        static $name: LazyLock<Regex> = LazyLock::new(|| {
            Regex::new(concat!(r"\A(?i-u:", $($part),+, r")\z")).expect("valid reader CSS pattern")
        });
    };
}

pattern!(ZERO_BODY_RESET, ws!(), r"*body", ws!(), r"*\{((?u:[^{}]+))\}", ws!(), r"*");
pattern!(ZERO_RESET_DECLARATION, r"(?:margin|padding)", ws!(), "*:", ws!(), "*", zero_length!(), "(?:", ws!(), "+", zero_length!(), "){0,3}");
pattern!(PARAGRAPH_RULE, ws!(), r"*(?:p|div)", ws!(), r"*\{((?u:[^{}]+))\}", ws!(), r"*");
pattern!(BLOCK_SPACING,
    r"(?:margin|padding)-(?:top|bottom|block-start|block-end)", ws!(), "*:", ws!(), "*", vertical_length!(),
    r"|(?:margin|padding)-block", ws!(), "*:", ws!(), "*", vertical_length!(), "(?:", ws!(), "+", vertical_length!(), ")?",
);
pattern!(VERTICAL_MARGIN, r"margin", ws!(), "*:", ws!(), "*", vertical_length!(), ws!(), "+", zero_length!(),
    "(?:", ws!(), "+", vertical_length!(), "(?:", ws!(), "+", zero_length!(), ")?)?");
pattern!(BODY_PAINT_SELECTOR, r"(?:\.([a-z_][a-z0-9_-]*)", ws!(), "+)?body");
pattern!(COLOR_SCHEME_MEDIA, r"@media", ws!(), r"*\(", ws!(), "*prefers-color-scheme", ws!(), "*:", ws!(), "*(light|dark)", ws!(), r"*\)");
pattern!(SOLID_PAINT_DECLARATION, r"(color|background(?:-color)?)", ws!(), "*:", ws!(), r"*([ -~\t\r\n\x0c]{1,64})");
pattern!(LAYOUT_SELECTOR, r"[a-zA-Z0-9_.*#>,+~ \t\r\n-]+");
pattern!(LAYOUT_DECLARATION, r"(?:margin|padding)(?:-top|-right|-bottom|-left)?", ws!(), "*:", ws!(), "*",
    layout_length!(), "(?:", ws!(), "+", layout_length!(), "){0,3}");
pattern!(RGB, r"rgb\(", ws!(), "*([0-9]{1,3})", ws!(), "*,", ws!(), "*([0-9]{1,3})", ws!(), "*,",
    ws!(), "*([0-9]{1,3})", ws!(), r"*\)");

pub(super) fn is_zero_body_reset_stylesheet(sheet: &Stylesheet) -> bool {
    if sheet.attribute_count != 0 {
        return false;
    }
    ZERO_BODY_RESET.captures(&sheet.css).is_some_and(|rule| {
        declarations(rule.get(1).expect("reset declaration capture").as_str())
            .all(|declaration| ZERO_RESET_DECLARATION.is_match(source_trim(declaration)))
    })
}

fn declarations(css: &str) -> impl Iterator<Item = &str> {
    let css = source_trim(css);
    css.strip_suffix(';').unwrap_or(css).split(';')
}

pub(super) fn paragraph_block_declarations(css: &str) -> Option<&str> {
    let rule = PARAGRAPH_RULE.captures(css)?.get(1)?.as_str();
    rule.split(';').all(|source| {
        let declaration = source_trim(source);
        declaration.is_empty() || is_block_spacing(declaration)
    }).then_some(rule)
}

pub(super) fn is_block_spacing(declaration: &str) -> bool {
    BLOCK_SPACING.is_match(declaration) || VERTICAL_MARGIN.is_match(declaration)
}

pub(super) fn contains_only_css_comments_and_whitespace(mut css: &str) -> bool {
    loop {
        css = css.trim_start_matches(css_whitespace);
        if css.is_empty() {
            return true;
        }
        let Some((_, rest)) = css.strip_prefix("/*").and_then(|after| after.split_once("*/")) else {
            return false;
        };
        css = rest;
    }
}

pub(super) fn is_layout_only_stylesheet(css: &str) -> bool {
    let Some((rules, rest)) = css.rsplit_once('}') else {
        return source_trim(css).is_empty();
    };
    source_trim(rest).is_empty() && rules.split('}').all(|rule| {
        rule.split_once('{').is_some_and(|(selector, body)| {
            LAYOUT_SELECTOR.is_match(source_trim(selector)) && body.split(';').all(|source| {
                let declaration = source_trim(source);
                declaration.is_empty() || LAYOUT_DECLARATION.is_match(declaration)
            })
        })
    })
}

const BASE: u8 = 1;
const LIGHT: u8 = 2;
const DARK: u8 = 4;

pub(super) struct BodyPaintStyle {
    pub(super) resets_padding: bool,
    pub(super) has_background: bool,
    pub(super) only_neutral_unconditional_paint: bool,
    schemes: u8,
    backgrounds: u8,
    foregrounds: u8,
    unique: bool,
}

impl BodyPaintStyle {
    fn record_paint(&mut self, scheme: u8, background: bool) {
        let recorded = if background { &mut self.backgrounds } else { &mut self.foregrounds };
        self.unique &= *recorded & scheme == 0;
        *recorded |= scheme;
        self.has_background |= background;
    }

    pub(super) fn has_paired_canvas(&self) -> bool {
        self.unique && self.backgrounds == self.schemes && self.foregrounds == self.schemes
    }
}

pub(super) fn body_paint_style(
    sheets: &[Stylesheet], root_has_style: bool, root_class: &str,
) -> Option<BodyPaintStyle> {
    if root_has_style || !sheets.iter().all(Stylesheet::plain_head) {
        return None;
    }
    let mut paint = BodyPaintStyle {
        resets_padding: false,
        has_background: false,
        only_neutral_unconditional_paint: true,
        schemes: BASE,
        backgrounds: 0,
        foregrounds: 0,
        unique: true,
    };
    for sheet in sheets {
        if !sheet.css.chars().all(css_whitespace) {
            parse_body_paint_style(&sheet.css, root_class, &mut paint)?;
        }
    }
    (paint.backgrounds != 0 || paint.foregrounds != 0).then_some(paint)
}

fn parse_body_paint_style(mut css: &str, root_class: &str, style: &mut BodyPaintStyle) -> Option<()> {
    let mut scheme = BASE;
    let mut found_rule = false;
    loop {
        css = css.trim_start_matches(source_whitespace);
        if css.is_empty() {
            break;
        }
        if scheme != BASE {
            if let Some(rest) = css.strip_prefix('}') {
                scheme = BASE;
                css = rest;
                continue;
            }
        }
        let (selector, source) = css.split_once('{')?;
        let selector = source_trim(selector);
        if scheme == BASE {
            if let Some(media) = COLOR_SCHEME_MEDIA.captures(selector) {
                scheme = if media[1].eq_ignore_ascii_case("light") { LIGHT } else { DARK };
                style.only_neutral_unconditional_paint = false;
                style.schemes |= scheme;
                css = source;
                continue;
            }
        }
        let body = BODY_PAINT_SELECTOR.captures(selector)?;
        if let Some(class) = body.get(1) {
            if !root_class.split_ascii_whitespace().any(|name| name == class.as_str()) {
                return None;
            }
        }
        let (body, rest) = source.split_once('}')?;
        for source in declarations(body) {
            let declaration = source_trim(source);
            if let Some(paint) = SOLID_PAINT_DECLARATION.captures(declaration) {
                if !source.bytes().all(|byte| (b' '..=b'~').contains(&byte) || matches!(byte, b'\t' | b'\r' | b'\n' | b'\x0c')) {
                    return None;
                }
                let background = !paint[1].eq_ignore_ascii_case("color");
                let rgb = solid_color(&paint[2])?;
                style.record_paint(scheme, background);
                style.only_neutral_unconditional_paint &= if background { is_paper(rgb) } else { is_ink(rgb) };
            } else if ZERO_RESET_DECLARATION.is_match(declaration) {
                style.resets_padding |= declaration.as_bytes().get(..7).is_some_and(|prefix| prefix.eq_ignore_ascii_case(b"padding"));
            } else {
                return None;
            }
        }
        found_rule = true;
        css = rest;
    }
    (found_rule && scheme == BASE).then_some(())
}

/// The neutral-paper proof accepts CSS hex, integer RGB and white/black only.
pub(super) fn solid_color(raw: &str) -> Option<u32> {
    if raw.encode_utf16().take(41).count() > 40 {
        return None;
    }
    let value = source_trim(raw);
    if value.eq_ignore_ascii_case("white") {
        return Some(0xffffff);
    }
    if value.eq_ignore_ascii_case("black") {
        return Some(0);
    }
    if let Some(hex) = value.strip_prefix('#') {
        if !hex.bytes().all(|byte| byte.is_ascii_hexdigit()) {
            return None;
        }
        let rgb = u32::from_str_radix(hex, 16).ok()?;
        return match hex.len() {
            3 => Some(((((rgb >> 8) & 15) * 17) << 16)
                | ((((rgb >> 4) & 15) * 17) << 8) | ((rgb & 15) * 17)),
            6 => Some(rgb),
            _ => None,
        };
    }
    let rgb = RGB.captures(value)?;
    Some((u32::from(rgb[1].parse::<u8>().ok()?) << 16)
        | (u32::from(rgb[2].parse::<u8>().ok()?) << 8)
        | u32::from(rgb[3].parse::<u8>().ok()?))
}

pub(super) fn is_paper(rgb: u32) -> bool {
    neutral(rgb, 240, 255, 10)
}

pub(super) fn is_ink(rgb: u32) -> bool {
    neutral(rgb, 0, 120, 18)
}

pub(super) fn neutral(rgb: u32, low: u32, high: u32, spread: u32) -> bool {
    let (r, g, b) = (rgb >> 16, (rgb >> 8) & 255, rgb & 255);
    let min = r.min(g).min(b);
    let max = r.max(g).max(b);
    min >= low && max <= high && max - min <= spread
}
