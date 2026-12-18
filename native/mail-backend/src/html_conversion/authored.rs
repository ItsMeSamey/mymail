//! Reader-only presentation over the already sanitized DOM. All selector
//! matches are against the sender's original tree; apply changes only after
//! both the contrast and newsletter plans have finished. No resource I/O.
use super::{attribute, cascade::*, name, row_policy, Handle, NodeData, RcDom};
use crate::reader_css::paint::{candidates, literal};
use alloc::{collections::BTreeMap, format, rc::Rc, string::{String, ToString}, vec, vec::Vec};
use core::fmt::Write;
use html5ever::{namespace_url, ns, parse_document, tendril::TendrilSink, tree_builder::{
    ElementFlags, NodeOrText::{AppendNode, AppendText}, TreeSink,
}, Attribute, QualName};
use regex::Regex;
use super::std::sync::LazyLock;
mod contrast;
mod newsletter;

pub struct Facts {
    pub bg: u32, pub browser: u32, pub adapted: bool, pub old: u32,
    pub raw: u32, pub fill: u32, pub visible: bool, pub button: bool,
    pub unproven: bool, pub image: bool, pub obscured: bool,
    pub fallback: bool, pub matte: bool, pub default_link: bool,
}

/// Color primitives are shared with the platform renderer. The entire scene
/// uses Rust calls, not a platform callback per element or CSS property.
pub struct Theme<'a> {
    pub surface: u32, pub ink: u32, pub muted: u32, pub link: u32,
    pub dark: bool, pub original: bool,
    pub tone: fn(u32) -> i32,
    pub rewrite: &'a dyn Fn(Option<&str>, bool) -> Option<String>,
    pub project: &'a dyn Fn(Facts, Option<&str>, u64) -> (u64, [u32; 7]),
}

fn contains(text: &str, needle: &str) -> bool {
    text.as_bytes().windows(needle.len()).any(|w| w.eq_ignore_ascii_case(needle.as_bytes()))
}
fn has(n: &Handle, key: &str) -> bool { attribute_is(n, key, |_| true) }
fn attr(n: &Handle, key: &str) -> String { attribute(n, key).unwrap_or_default() }
fn set(n: &Handle, key: &str, value: &str) {
    let NodeData::Element { attrs, .. } = &n.data else { return; };
    let mut attrs = attrs.borrow_mut();
    if let Some(a) = attrs.iter_mut().find(|a| a.name.local.as_ref() == key) { a.value = value.into(); }
    else { attrs.push(Attribute { name: QualName::new(None, ns!(), key.into()), value: value.into() }); }
}
fn append_style(n: &Handle, extra: &str) { set(n, "style", &(attr(n, "style") + extra)); }
fn color(s: &str, alpha: bool) -> Option<u32> {
    let units: Vec<_> = s.trim().encode_utf16().take(129).collect();
    if units.is_empty() || units.len() > 128 { return None; }
    literal(&units, alpha)
}
fn css(c: u32) -> String { format!("#{:08x}", c.rotate_left(8)) }
fn text(n: &Handle) -> bool {
    matches!(&n.data, NodeData::Text { contents } if !contents.borrow().chars()
        .all(|c| matches!(c, ' ' | '\t' | '\r' | '\n' | '\x0c')))
}
fn element(dom: &RcDom, tag: &str) -> Handle {
    dom.create_element(QualName::new(None, ns!(html), tag.into()), Vec::new(), ElementFlags::default())
}
fn prepend(dom: &RcDom, head: &Handle, css: &str) {
    let style = element(dom, "style");
    dom.append(&style, AppendText(css.into()));
    dom.append(head, AppendNode(style));
    head.children.borrow_mut().rotate_right(1);
}

fn rows(elements: &[Element]) -> bool {
    let mut accepted = vec![false; elements.len()];
    for (i, e) in elements.iter().enumerate().skip(1) {
        let tag = name(&e.node);
        accepted[i] = e.parent.is_some_and(|p| p == 0 || accepted[p]) && row_policy::keep_element(tag) &&
            matches!(&e.node.data, NodeData::Element { name, .. } if name.ns == ns!(html));
        if accepted[i] && matches!(tag, "td" | "th") &&
            attribute_is(&e.node, "rowspan", |v| row_policy::row_span(v, 2) != 1) { return true; }
    }
    false
}

/// None retains the original exact input (including object identity in JNI).
/// The table preflight is independent of whether we needed a paint change.
pub fn project(html: &str, theme: Theme<'_>) -> (Option<String>, bool) {
    static BODY: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)<body\b[^>]{0,2048}\s(?:text|link|vlink|alink)\s*=").unwrap());
    if html.encode_utf16().take(2_097_153).count() > 2_097_152 { return (None, false); }
    let gradient = contains(html, "gradient(");
    let opacity = contains(html, "opacity");
    let legacy = contains(html, "<font") || BODY.is_match(html);
    if !gradient && !opacity && !legacy && (theme.original || !contains(html, "color") && !contains(html, "background")) {
        return (None, false);
    }
    let mut options = html5ever::ParseOpts::default();
    options.tree_builder.scripting_enabled = false;
    let dom = parse_document(RcDom::default(), options).one(html);
    let Some(elements) = index(&dom.document, &mut || true).filter(|v| v.len() <= 12000) else { return (None, false); };
    let get = |tag: &str| elements.iter().find(|e| name(&e.node) == tag).map(|e| e.node.clone());
    let (Some(root), Some(head), Some(body)) = (get("html"), get("head"), get("body")) else { return (None, false); };
    let extended = !theme.original && contains(html, "rowspan") && rows(&elements);
    let wrappers = if !theme.original && theme.surface >> 24 == 255 {
        newsletter::wrappers(&root, &body, &elements)
    } else { Vec::new() };
    let mut changes = newsletter::plan(&theme, &elements, gradient);
    let guards = if theme.original && !opacity { Vec::new() } else {
        contrast::plan(&theme, &elements, &body, &mut changes.buttons)
    };
    let hints = if legacy { newsletter::legacy(&elements, &body) } else { String::new() };
    if !changes.adapt && !changes.gradient && guards.is_empty() && hints.is_empty() && wrappers.is_empty() {
        return (None, extended);
    }
    if guards.iter().any(|edit| edit.link) {
        prepend(&dom, &head, &format!(":where(body:not([link]) a[data-email-reader-default-link]:link:not(:active)){{color:{}}}", css(theme.link)));
    }
    if changes.gradient { set(&body, "data-email-reader-local-gradient", ""); }
    if changes.adapt { changes.apply(&theme, &dom, &head, &body); }
    if !hints.is_empty() { prepend(&dom, &head, &hints); }
    if guards.iter().any(|edit| edit.invisible) { set(&body, "data-email-reader-invisible-layout", ""); }
    for edit in guards { edit.apply(&dom); }
    for node in wrappers { append_style(&node, ";background-color:transparent!important"); }
    let result = crate::reader_extract::serialize_display(&dom, root);
    ((!result.is_empty()).then_some(result), extended)
}
