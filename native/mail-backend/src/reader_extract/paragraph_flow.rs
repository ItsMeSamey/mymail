//! Recognize the bounded subset whose paragraph margins may collapse in the reader.
extern crate std;

use self::std::{rc::Rc, sync::OnceLock};
use html5ever::{ns, Attribute, LocalName, QualName};
use markup5ever_rcdom::{Handle, NodeData};
use regex::Regex;

pub(super) const MAX_PROSE_NODES: usize = 512;
pub(super) const BODY_MARGIN_ATTRIBUTES: &[&str] = &["marginwidth", "leftmargin", "rightmargin"];
pub(super) const FLOW_INLINE_TAGS: &[&str] = &[
    "span", "br", "b", "strong", "i", "em", "u", "s", "del", "ins", "a", "font", "code",
    "sup", "sub", "small",
];
pub(super) const ZERO_LENGTH: &str = r"(?:0+(?:\.0+)?|\.0+)(?:px|em|rem|%)?";
pub(super) const VERTICAL_PADDING_LENGTH: &str =
    r"(?:(?:0+(?:\.0+)?|\.0+)(?:px|em|rem|%)?|(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)(?:px|em|rem|%))";

pub(super) fn mark(
    body: &Handle,
    original: &Handle,
    head: &Handle,
    sheets: &[Handle],
    sources: &[&str],
) {
    let children = body.children.borrow();
    if !(1..=MAX_PROSE_NODES).contains(&children.len())
        || children.iter().find_map(tag) != Some("p")
        || BODY_MARGIN_ATTRIBUTES.iter().any(|name| has_attr(body, name))
        || original.children.borrow().iter().any(|node| {
            tag(node) == Some("html") && has_attr(node, "style")
        })
        || has_attr(body, "hidden")
        || !with_style(body, |style| paragraph_box_style(style, false))
    {
        return;
    }

    let mut explicit_first_top = false;
    let head_children = head.children.borrow();
    if sheets.len() != sources.len() {
        return;
    }
    for (sheet, source) in sheets.iter().zip(sources) {
        if contains_only_css_comments_and_whitespace(source) {
            continue;
        }
        if !head_children.iter().any(|node| Rc::ptr_eq(node, sheet))
            || !matches!(&sheet.data, NodeData::Element { attrs, .. } if attrs.borrow().is_empty())
        {
            return;
        }
        let Some(declarations) = paragraph_declarations(source) else {
            return;
        };
        if !matches!(source.trim_start_matches(kotlin_whitespace).as_bytes().first().copied(), Some(b'p' | b'P'))
            || !simple_spacing_declarations(declarations)
        {
            return;
        }
        explicit_first_top |= sets_block_start_margin(declarations);
    }

    let mut first = true;
    let mut budget = MAX_PROSE_NODES;
    for child in children.iter() {
        if matches!(&child.data, NodeData::Text { contents } if jsoup_blank(&contents.borrow())) {
            continue;
        }
        if tag(child) != Some("p")
            || has_attr(child, "hidden")
            || !with_style(child, |style| paragraph_box_style(style, true))
        {
            return;
        }
        if first {
            explicit_first_top |= with_style(child, sets_block_start_margin);
            first = false;
        }
        let mut has_text = false;
        if !visit_paragraph(child, false, &mut budget, &mut has_text) || !has_text {
            return;
        }
    }

    // The cleaned document retains the original doctype; quirks drops only a default margin.
    let trim_first = !explicit_first_top && !original.children.borrow().iter().any(|node| {
        matches!(&node.data, NodeData::Doctype { .. })
    });
    let value = if trim_first { "quirks" } else { "collapse" };
    if let NodeData::Element { attrs, .. } = &body.data {
        let mut attrs = attrs.borrow_mut();
        if let Some(attr) = attrs.iter_mut().find(|attr| is_attr(attr, "data-email-reader-paragraph-flow")) {
            attr.value = value.into();
        } else {
            attrs.push(Attribute {
                name: QualName::new(None, ns!(), LocalName::from("data-email-reader-paragraph-flow")),
                value: value.into(),
            });
        }
    }
}

fn visit_paragraph(node: &Handle, nested: bool, budget: &mut usize, has_text: &mut bool) -> bool {
    if *budget == 0 {
        return false;
    }
    *budget -= 1;
    match &node.data {
        NodeData::Text { contents } if !jsoup_blank(&contents.borrow()) => *has_text = true,
        NodeData::Element { name, .. } if nested => {
            if !FLOW_INLINE_TAGS.contains(&name.local.as_ref())
                || has_attr(node, "style") || has_attr(node, "hidden")
            {
                return false;
            }
        }
        _ => {}
    }
    node.children.borrow().iter().all(|child| visit_paragraph(child, true, budget, has_text))
}

fn tag(node: &Handle) -> Option<&str> {
    match &node.data {
        NodeData::Element { name, .. } => Some(name.local.as_ref()),
        _ => None,
    }
}

fn is_attr(attr: &Attribute, name: &str) -> bool {
    attr.name.ns == ns!() && attr.name.local.as_ref() == name
}

fn has_attr(node: &Handle, name: &str) -> bool {
    matches!(&node.data, NodeData::Element { attrs, .. } if attrs.borrow().iter().any(|attr| is_attr(attr, name)))
}

fn with_style<T>(node: &Handle, use_style: impl FnOnce(&str) -> T) -> T {
    if let NodeData::Element { attrs, .. } = &node.data {
        let attrs = attrs.borrow();
        if let Some(style) = attrs.iter().find(|attr| is_attr(attr, "style")) {
            return use_style(&style.value);
        }
    }
    use_style("")
}

fn css_whitespace(c: char) -> bool {
    matches!(c, ' ' | '\t' | '\r' | '\n' | '\x0c')
}

fn jsoup_blank(text: &str) -> bool {
    text.chars().all(css_whitespace)
}

fn kotlin_whitespace(c: char) -> bool {
    (c.is_whitespace() && c != '\u{85}') || ('\u{1c}'..='\u{1f}').contains(&c)
}

pub(super) fn contains_only_css_comments_and_whitespace(mut css: &str) -> bool {
    loop {
        css = css.trim_start_matches(css_whitespace);
        if css.is_empty() {
            return true;
        }
        let Some((_, remainder)) = css.strip_prefix("/*").and_then(|comment| comment.split_once("*/")) else {
            return false;
        };
        css = remainder;
    }
}

fn regex(slot: &'static OnceLock<Regex>, expression: impl FnOnce() -> Regex) -> &'static Regex {
    slot.get_or_init(expression)
}

pub(super) fn is_text_style(declaration: &str) -> bool {
    static PATTERN: OnceLock<Regex> = OnceLock::new();
    regex(&PATTERN, || Regex::new(
        r"(?i-u:\A(?:color|font-size|font-style|font-weight|text-align|text-decoration)\s*:\s*[#a-z0-9.% -]+\z)"
    ).expect("text style pattern")).is_match(declaration)
}

pub(super) fn is_font_family(declaration: &str) -> bool {
    static PATTERN: OnceLock<Regex> = OnceLock::new();
    regex(&PATTERN, || {
        let name = r#"(?:[a-z0-9 -]+|'[a-z0-9 -]+'|"[a-z0-9 -]+")"#;
        Regex::new(&alloc::format!(r"(?i-u:\Afont-family\s*:\s*{name}(?:\s*,\s*{name})*\z)"))
            .expect("font family pattern")
    }).is_match(declaration)
}

pub(super) fn is_line_height(declaration: &str) -> bool {
    static PATTERN: OnceLock<Regex> = OnceLock::new();
    regex(&PATTERN, || Regex::new(
        r"(?i-u:\Aline-height\s*:\s*(?:normal|(?:[0-9]+(?:\.[0-9]+)?|\.[0-9]+)(?:px|em|rem|%)?)\z)"
    ).expect("line height pattern")).is_match(declaration)
}

fn paragraph_box_style(style: &str, allow_margin: bool) -> bool {
    static PATTERN: OnceLock<Regex> = OnceLock::new();
    style.encode_utf16().take(257).count() <= 256 && style.split(';').all(|part| {
        let declaration = part.trim_matches(kotlin_whitespace);
        declaration.is_empty()
            || is_text_style(declaration)
            || is_font_family(declaration)
            || is_line_height(declaration)
            || (regex(&PATTERN, || Regex::new(
                r"(?i-u:\A(?:margin|padding|border)(?:-(?:top|bottom|left|right|block|block-start|block-end))?\s*:\s*[a-z0-9.#% -]+\z)"
            ).expect("paragraph box pattern")).is_match(declaration)
                && (allow_margin || !declaration.get(..6).is_some_and(|prefix| prefix.eq_ignore_ascii_case("margin"))))
    })
}

fn sets_block_start_margin(style: &str) -> bool {
    style.split(';').any(|part| {
        let property = part.split(':').next().unwrap_or("").trim_matches(kotlin_whitespace);
        ["margin", "margin-top", "margin-block", "margin-block-start"].iter()
            .any(|name| property.eq_ignore_ascii_case(name))
    })
}

fn paragraph_declarations(css: &str) -> Option<&str> {
    static PATTERN: OnceLock<Regex> = OnceLock::new();
    regex(&PATTERN, || Regex::new(
        r"\A(?i-u:\s*(?:p|div)\s*\{)([^{}]+)(?-u:\}\s*)\z"
    ).expect("paragraph rule pattern")).captures(css)?.get(1).map(|capture| capture.as_str())
}

pub(super) fn has_only_paragraph_block_spacing(css: &str) -> bool {
    paragraph_declarations(css).is_some_and(simple_spacing_declarations)
}

fn simple_spacing_declarations(declarations: &str) -> bool {
    declarations.split(';').all(|part| {
        let declaration = part.trim_matches(kotlin_whitespace);
        declaration.is_empty() || is_block_spacing(declaration)
    })
}

pub(super) fn is_block_spacing(declaration: &str) -> bool {
    static PATTERN: OnceLock<Regex> = OnceLock::new();
    regex(&PATTERN, || {
        let val = VERTICAL_PADDING_LENGTH;
        let zero = ZERO_LENGTH;
        Regex::new(&alloc::format!(
            r"(?i-u:\A(?:(?:margin|padding)-(?:top|bottom|block-start|block-end)\s*:\s*{val}|(?:margin|padding)-block\s*:\s*{val}(?:\s+{val})?|margin\s*:\s*{val}\s+{zero}(?:\s+{val}(?:\s+{zero})?)?)\z)"
        )).expect("paragraph block spacing pattern")
    }).is_match(declaration)
}
