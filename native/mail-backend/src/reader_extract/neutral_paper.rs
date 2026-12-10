//! Bounded proof for neutral text on opaque paper. The caller must rule out
//! competing sender stylesheet paint before applying these markers.
extern crate std;

use self::std::sync::OnceLock;
use super::body_paint::{is_ink, is_paper, neutral, solid_color};
use alloc::{format, rc::Rc, string::String, vec::Vec};
use core::cell::Ref;
use html5ever::{ns, Attribute, QualName};
use markup5ever_rcdom::{Handle, NodeData};
use regex::Regex;

const MAX_INLINE_STYLE_UNITS: usize = 512;
const SURFACES: &[&str] = &[
    "body", "center", "div", "table", "thead", "tbody", "tfoot", "tr", "td", "th", "p", "blockquote",
];
const NORMAL_FLOW: &[&str] = &["a", "span", "b", "strong", "i", "em", "u", "s", "small", "br"];
const SIMPLE_ATTRS: &[&str] = &["id", "dir", "lang"];
const SIMPLE_TAGS: &[&str] = &["p", "div", "span", "b", "strong", "em", "i", "small", "br", "a"];

pub(super) fn is_neutral_stylesheet_color(value: &str, background: bool) -> Option<bool> {
    let solid = solid_color(value)?;
    Some(if background { is_paper(solid) } else { is_ink(solid) })
}

pub(super) fn mark_inline_text_cell(cell: &Handle) {
    let Some(attrs) = attributes(cell) else { return };
    let inline = attr(&attrs, "style").unwrap_or_default();
    // Only CSS whitespace is accepted, not Kotlin's broader trim semantics.
    if inline.len() > MAX_INLINE_STYLE_UNITS
        || !inline
            .bytes()
            .all(|b| matches!(b, b' '..=b'~' | b'\t' | b'\r' | b'\n' | 12))
    {
        return;
    }
    let Some(paint) = paint(cell, true, inline) else { return };
    drop(attrs);
    if is_neutral_paint(paint) {
        mark_role(cell, "paper");
    }
}

pub(super) fn mark(body: &Handle, allow_backdrop: bool, neutral_stylesheet_canvas: bool) {
    let mut proof = PaperProof {
        backdrop_safe: allow_backdrop,
        stylesheet_canvas: neutral_stylesheet_canvas,
        budget: 512,
        text_budget: 8192,
        papers: Vec::new(),
        link_depth: None,
        keep_outer_paper: false,
        markers: Vec::new(),
    };
    if proof.walk(body, 0).is_none() {
        return;
    }
    for (element, role) in proof.markers {
        mark_role(&element, if role == "paper" && proof.backdrop_safe { "backdrop" } else { role });
    }
}

struct Paper {
    depth: usize,
    marker_start: usize,
    has_text: bool,
    has_image: bool,
}

struct PaperProof {
    backdrop_safe: bool,
    stylesheet_canvas: bool,
    budget: usize,
    text_budget: usize,
    papers: Vec<Paper>,
    link_depth: Option<usize>,
    keep_outer_paper: bool,
    markers: Vec<(Handle, &'static str)>,
}

impl PaperProof {
    // The node budget also bounds recursion. Do not queue arbitrarily many siblings.
    fn walk(&mut self, node: &Handle, depth: usize) -> Option<()> {
        self.budget = self.budget.checked_sub(1)?;
        if self.inspect(node, depth)? {
            for child in node.children.borrow().iter() {
                self.walk(child, depth + 1)?;
            }
        }

        if self.papers.last().is_some_and(|paper| paper.depth == depth) {
            let paper = self.papers.pop()?;
            if let Some(parent) = self.papers.last_mut() {
                parent.has_text |= paper.has_text;
                parent.has_image |= paper.has_image;
                // An image-only matte owns its fill and its inherited link/alt ink.
                self.keep_outer_paper |= paper.has_image && !paper.has_text;
            } else if !paper.has_text || self.keep_outer_paper {
                self.markers.truncate(paper.marker_start);
            }
        }
        if self.link_depth == Some(depth) {
            self.link_depth = None;
        }
        Some(())
    }

    // None aborts the whole proof; Some(false) skips only this independent layer.
    fn inspect(&mut self, node: &Handle, depth: usize) -> Option<bool> {
        if let (NodeData::Text { contents }, Some(paper)) = (&node.data, self.papers.last_mut()) {
            if !paper.has_text {
                for unit in contents.borrow().encode_utf16() {
                    self.text_budget = self.text_budget.checked_sub(1)?;
                    if !unit_whitespace(unit) {
                        paper.has_text = true;
                        break;
                    }
                }
            }
        }
        let Some(attrs) = attributes(node) else { return Some(true) };
        let tag = tag_name(node);
        let paint = paint(node, self.backdrop_safe, attr(&attrs, "style").unwrap_or_default())?;
        let is_surface = SURFACES.contains(&tag);
        if self.backdrop_safe && (!paint.normal_flow || !(is_surface || NORMAL_FLOW.contains(&tag))
            || ["align", "rowspan", "colspan"].iter().any(|key| attr(&attrs, key).is_some()))
        {
            self.backdrop_safe = false;
        }
        let background = paint.background.or((depth == 0 && self.stylesheet_canvas).then_some(0xffffff));
        let foreground = paint.foreground;
        if background.is_some_and(|bg| !is_paper(bg)) {
            self.backdrop_safe = false;
            // An independent opaque fill with explicit ink retains the sender colors.
            return (self.papers.is_empty() || foreground.is_some()).then_some(false);
        }
        if background.is_some() && !is_surface {
            return None;
        }
        if background.is_none() && self.papers.is_empty() && foreground.is_some_and(|fg| !is_ink(fg)) {
            // A descendant panel could inherit this sender ink despite declaring a fill.
            self.backdrop_safe = false;
            return Some(false);
        }
        if background.is_some() {
            if self.papers.is_empty() {
                self.keep_outer_paper = false;
            }
            self.papers.push(Paper {
                depth, marker_start: self.markers.len(), has_text: false, has_image: false,
            });
        }
        let link = tag == "a" && attr(&attrs, "href").is_some();
        let Some(paper) = self.papers.last_mut() else {
            if link {
                self.backdrop_safe = false;
            }
            return Some(!link);
        };
        paper.has_image |= tag == "img";
        if link {
            self.link_depth = Some(depth);
        }
        if foreground.is_some_and(|fg| !is_ink(fg)) && self.link_depth.is_none() {
            return None;
        }
        let role = if background.is_some() {
            if self.link_depth.is_some() {
                return None;
            }
            Some(if depth == 0 { "canvas" } else { "paper" })
        } else if self.link_depth.is_some()
            && (self.link_depth == Some(depth) || foreground.is_some() || tag == "table")
        {
            Some("link")
        } else if foreground.is_some() || tag == "table" {
            // A quirks-mode table can reset inherited ink to document text color.
            Some("ink")
        } else {
            None
        };
        if let Some(role) = role {
            self.markers.push((node.clone(), role));
        }
        Some(true)
    }
}

pub(super) fn mark_simple_prose(
    body: &Handle,
    css: Option<&str>,
    on_proven_surface: impl FnOnce(&Handle, &str),
) {
    let Some((surface, declarations)) = simple_surface(body, css) else { return };
    let Some(paint) = paint(&surface, true, &declarations) else { return };
    if !is_neutral_paint(paint) {
        return;
    }
    let mut proof = ProseProof { remaining: 64, has_plain_text: false, accents: Vec::new(), links: Vec::new() };
    if proof.walk(&surface, true, false).is_none() || !proof.has_plain_text {
        return;
    }

    // A class appended to body after cleaning may match the sole sender rule.
    // Keep that proven empty outer body transparent in this case.
    set_attr(body, "data-email-reader-light-paper", "");
    if !Rc::ptr_eq(body, &surface) {
        set_attr(&surface, "data-email-reader-light-paper", "");
    }
    mark_role(body, "canvas");
    if !Rc::ptr_eq(body, &surface) {
        mark_role(&surface, "backdrop");
    }
    on_proven_surface(&surface, &declarations);
    for link in proof.links {
        mark_role(&link, "link");
    }
    for (span, ink) in proof.accents {
        let Some(attrs) = attributes(&span) else { continue };
        let original = attr(&attrs, "style").unwrap_or_default().trim_end_matches(kotlin_whitespace);
        let original = original.strip_suffix(';').unwrap_or(original);
        let style = format!("{original}; --smallthings-email-reader-accent: #{ink:06x}");
        drop(attrs);
        set_attr(&span, "style", &style);
        mark_role(&span, "accent");
    }
}

fn simple_surface(body: &Handle, css: Option<&str>) -> Option<(Handle, String)> {
    let attrs = attributes(body)?;
    let Some(css) = css else {
        return attrs.iter().all(|a| permitted(a, "style"))
            .then(|| (body.clone(), String::from(attr(&attrs, "style").unwrap_or_default())));
    };
    let children = body.children.borrow();
    if exceeds_units(css, 512) || children.len() > 16 || !attrs.iter().all(simple_attr) {
        return None;
    }
    static RULE: OnceLock<Regex> = OnceLock::new();
    let rule = pattern(&RULE, r"\A[\x09-\x0d ]*\.([a-zA-Z][a-zA-Z0-9_-]{0,63})[\x09-\x0d ]*\{([^{}]+)\}[\x09-\x0d ]*\z").captures(css)?;
    let mut surface = None;
    for node in children.iter() {
        match &node.data {
            NodeData::Element { .. } if surface.is_none() => surface = Some(node),
            NodeData::Text { contents } if {
                let text = contents.borrow();
                !exceeds_units(&text, 64) && text.bytes().all(|b| matches!(b, b' ' | b'\t' | b'\n' | 12 | b'\r'))
            } => {}
            _ => return None,
        }
    }
    let surface = surface?;
    let attrs = attributes(surface)?;
    if tag_name(surface) != "div" || attr(&attrs, "class") != rule.get(1).map(|c| c.as_str())
        || !attrs.iter().all(|a| permitted(a, "class"))
    {
        return None;
    }
    Some((surface.clone(), String::from(rule.get(2)?.as_str())))
}

struct ProseProof {
    remaining: usize,
    has_plain_text: bool,
    accents: Vec<(Handle, u32)>,
    links: Vec<Handle>,
}

impl ProseProof {
    fn walk(&mut self, node: &Handle, root: bool, parent_accent: bool) -> Option<()> {
        self.remaining = self.remaining.checked_sub(1)?;
        let mut accent = false;
        if !root {
            if let NodeData::Text { contents } = &node.data {
                if !self.has_plain_text && !parent_accent {
                    self.has_plain_text = contents.borrow().encode_utf16().take(64).any(|u| !unit_whitespace(u));
                }
                return Some(());
            }
            let attrs = attributes(node)?;
            let tag = tag_name(node);
            if !SIMPLE_TAGS.contains(&tag) {
                return None;
            }
            let link = tag == "a" && attr(&attrs, "href").is_some();
            if !attrs.iter().all(|a| permitted(a, "style") || link && attr_is(a, "href")) {
                return None;
            }
            if let Some(inline) = attr(&attrs, "style") {
                let children = node.children.borrow();
                if exceeds_units(inline, 80) || !(tag == "span" || link) ||
                    !matches!(children.as_slice(), [child] if matches!(&child.data, NodeData::Text { .. }))
                {
                    return None;
                }
                static DECLARATION: OnceLock<Regex> = OnceLock::new();
                let declaration = pattern(&DECLARATION, r"\A[\x09-\x0d ]*(?i-u:color)[\x09-\x0d ]*:[\x09-\x0d ]*([^;]+?)[\x09-\x0d ]*;?[\x09-\x0d ]*\z").captures(inline)?;
                let ink = solid_color(declaration.get(1)?.as_str())?;
                if neutral(ink, 0, 255, 18) {
                    return None;
                }
                self.accents.push((node.clone(), ink));
                accent = true;
            } else if link {
                self.links.push(node.clone());
            }
        }
        for child in node.children.borrow().iter() {
            self.walk(child, false, accent)?;
        }
        Some(())
    }
}

#[derive(Clone, Copy)]
struct Paint {
    background: Option<u32>,
    foreground: Option<u32>,
    normal_flow: bool,
}

fn is_neutral_paint(paint: Paint) -> bool {
    paint.normal_flow && paint.background.is_some_and(is_paper) && paint.foreground.is_some_and(is_ink)
}

fn paint(node: &Handle, check_normal_flow: bool, inline: &str) -> Option<Paint> {
    let attrs = attributes(node)?;
    if attr(&attrs, "background").is_some() || exceeds_units(inline, MAX_INLINE_STYLE_UNITS) {
        return None;
    }
    let mut background = match attr(&attrs, "bgcolor") {
        Some(value) => Some(solid_color(value)?),
        None => None,
    };
    let ink = if tag_name(node) == "body" { "text" } else { "color" };
    let mut foreground = match attr(&attrs, ink) {
        Some(value) => Some(solid_color(value)?),
        None => None,
    };
    if inline.is_empty() {
        return Some(Paint { background, foreground, normal_flow: true });
    }
    static TRANSPARENT: OnceLock<Regex> = OnceLock::new();
    if check_normal_flow && tag_name(node) == "div" && inline.is_ascii()
        && pattern(&TRANSPARENT, r"(?i-u)\A[ \t\r\n\x0c]*background(?:-color)?[ \t\r\n\x0c]*:[ \t\r\n\x0c]*transparent[ \t\r\n\x0c]*;?[ \t\r\n\x0c]*\z").is_match(inline)
        && attrs.iter().all(|a| permitted(a, "style"))
    {
        return Some(Paint { background: None, foreground: None, normal_flow: true });
    }
    let mut normal_flow = check_normal_flow;
    for declaration in inline.split(';') {
        if declaration.chars().all(kotlin_whitespace) {
            continue;
        }
        let (property, value) = declaration.split_once(':')?;
        let value = value.trim_matches(kotlin_whitespace);
        let property = property.trim_matches(kotlin_whitespace).to_lowercase();
        match property.as_str() {
            "background" | "background-color" => background = Some(solid_color(value)?),
            "color" => foreground = Some(solid_color(value)?),
            property => {
                if !layout(property) || value.is_empty()
                    || !value.bytes().all(|b| b.is_ascii_alphanumeric() || b".,% '\"-".contains(&b))
                {
                    return None;
                }
                // Layout declarations other than a positive padding inset can overlap siblings.
                if normal_flow && (!property.starts_with("padding") || !positive_inset(value)) {
                    normal_flow = false;
                }
            }
        }
    }
    Some(Paint { background, foreground, normal_flow })
}

fn layout(property: &str) -> bool {
    matches!(property,
        "margin" | "margin-top" | "margin-right" | "margin-bottom" | "margin-left"
        | "padding" | "padding-top" | "padding-right" | "padding-bottom" | "padding-left"
        | "width" | "min-width" | "max-width" | "height" | "min-height" | "max-height"
        | "font-family" | "font-size" | "font-weight" | "font-style" | "line-height"
        | "letter-spacing" | "text-align" | "text-decoration" | "vertical-align"
        | "border-spacing" | "border-collapse" | "table-layout" | "display")
}

fn positive_inset(value: &str) -> bool {
    static INSET: OnceLock<Regex> = OnceLock::new();
    const LENGTH: &str = r"(?:0|(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)(?:px|em|rem|%))";
    INSET.get_or_init(|| {
        Regex::new(&format!(r"(?i-u)\A{LENGTH}(?:[\x09-\x0d ]+{LENGTH}){{0,3}}\z")).expect("valid inset pattern")
    }).is_match(value)
}

fn pattern(slot: &'static OnceLock<Regex>, source: &str) -> &'static Regex {
    slot.get_or_init(|| Regex::new(source).expect("valid neutral paper pattern"))
}

fn exceeds_units(value: &str, max: usize) -> bool {
    value.len() > max && value.encode_utf16().nth(max).is_some()
}

fn unit_whitespace(unit: u16) -> bool {
    char::from_u32(unit.into()).is_some_and(kotlin_whitespace)
}

fn kotlin_whitespace(c: char) -> bool {
    matches!(c, '\u{0009}'..='\u{000d}' | '\u{001c}'..='\u{0020}' | '\u{00a0}' | '\u{1680}'
        | '\u{2000}'..='\u{200a}' | '\u{2028}' | '\u{2029}' | '\u{202f}' | '\u{205f}' | '\u{3000}')
}

fn attributes(node: &Handle) -> Option<Ref<'_, Vec<Attribute>>> {
    match &node.data {
        NodeData::Element { attrs, .. } => Some(attrs.borrow()),
        _ => None,
    }
}

fn tag_name(node: &Handle) -> &str {
    match &node.data {
        NodeData::Element { name, .. } => name.local.as_ref(),
        _ => "",
    }
}

fn attr_is(attr: &Attribute, key: &str) -> bool {
    attr.name.ns == ns!() && attr.name.local.as_ref() == key
}

fn attr<'a>(attrs: &'a [Attribute], key: &str) -> Option<&'a str> {
    attrs.iter().find(|a| attr_is(a, key)).map(|a| a.value.as_ref())
}

fn simple_attr(attr: &Attribute) -> bool {
    attr.name.ns == ns!() && SIMPLE_ATTRS.contains(&attr.name.local.as_ref())
}

fn permitted(attr: &Attribute, extra: &str) -> bool {
    simple_attr(attr) || attr_is(attr, extra)
}

fn mark_role(node: &Handle, role: &str) {
    set_attr(node, "data-email-reader-neutral", role);
}

fn set_attr(node: &Handle, key: &str, value: &str) {
    let NodeData::Element { attrs, .. } = &node.data else { return };
    let mut attrs = attrs.borrow_mut();
    if let Some(attr) = attrs.iter_mut().find(|a| attr_is(a, key)) {
        attr.value = value.into();
    } else {
        attrs.push(Attribute { name: QualName::new(None, ns!(), key.into()), value: value.into() });
    }
}
