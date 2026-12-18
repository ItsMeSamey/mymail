//! Bounded proof for a text-only inline card with a separate prose label.
extern crate std;
use alloc::{collections::BTreeSet, rc::Rc, string::String, vec, vec::Vec};
use markup5ever_rcdom::{Handle, NodeData};
use regex::{Captures, Regex};
use self::std::sync::OnceLock;

const DOCUMENT_ATTRIBUTES: &[&str] = &["class", "id", "lang", "dir"];
const CARD_ATTRIBUTES: &[&str] = &["style", "align", "valign", "width", "height"];
const TEXT_TAGS: &[&str] = &["p", "span", "strong", "b", "em", "i", "small", "br", "code", "cite", "q", "s", "strike"];
const CSS_CLASS: &str = r"([a-zA-Z][a-zA-Z0-9_-]{0,63})";
const MAX_CSS_CHARS: usize = 2048;
const MAX_NODES: usize = 128;
const MAX_TEXT_CHARS: usize = 8192;

struct Patterns {
    border: Regex,
    spacing: Regex,
    paint: Regex,
    importance: Regex,
}
impl Patterns {
    fn get() -> Option<&'static Self> {
        static PATTERNS: OnceLock<Option<Patterns>> = OnceLock::new();
        PATTERNS.get_or_init(|| Some(Self {
            border: Regex::new(&[r"(?i)\.", CSS_CLASS,
                r"\s*\{\s*border\s*:\s*[0-9]{1,2}px\s+solid\s+#[a-f0-9]{3}(?:[a-f0-9]{3})?\s*;?\s*\}"].concat()).ok()?,
            spacing: Regex::new(&[r"(?i)@media\s+screen\s+and\s+\(\s*max-width\s*:\s*[0-9]{1,4}px\s*\)\s*\{\s*\.", CSS_CLASS,
                r"\s+p\s*\{\s*margin-block\s*:\s*[0-9]{1,3}px(?:\s+[0-9]{1,3}px)?\s*;?\s*\}\s*\}"].concat()).ok()?,
            paint: Regex::new(&[r"(?i)@media\s*\(\s*prefers-color-scheme\s*:\s*dark\s*\)\s*\{\s*\.", CSS_CLASS,
                r"\s*\{([^{}]{1,256})\}\s*\}"].concat()).ok()?,
            importance: Regex::new(r"(?i)\s*!\s*important$").ok()?,
        })).as_ref()
    }
}

#[derive(Default)]
struct Rules<'a> {
    layout: BTreeSet<&'a str>,
    paint: BTreeSet<&'a str>,
}

pub(super) fn mark(
    dirty: &Handle,
    clean: &Handle,
    body: &Handle,
    standards_mode: bool,
    stylesheets: &[&str],
    display_body_classes: &[&str],
    mut mark_prose: impl FnMut(&Handle),
) {
    // Class selectors can match case-insensitively in quirks mode. Require
    // both the parsed mode and a standard doctype on the rendered document.
    if !standards_mode || body.children.borrow().len() > 8
        || !has_standard_doctype(dirty) || !has_standard_doctype(clean)
    {
        return;
    }
    let Some(root) = first_tag(clean, "html") else { return };
    let Some(sender_root) = first_tag(dirty, "html") else { return };
    if !allowed_attrs(&sender_root, &[]) || !allowed_attrs(body, &[])
        || display_body_classes.len() > 16
        || display_body_classes.iter().any(|class| {
            class.encode_utf16().take(129).count() > 128 || class.chars().any(kotlin_whitespace)
        })
    {
        return;
    }
    let children: Vec<_> = body.children.borrow().iter().filter(|node| tag(node).is_some()).cloned().collect();
    let [label, table] = children.as_slice() else { return };
    if !matches!(tag(label), Some("div" | "p")) || tag(table) != Some("table")
        || body.children.borrow().iter().any(|node| {
            if let NodeData::Text { contents } = &node.data {
                let text = contents.borrow();
                text.len() > 128 || !text.bytes().all(css_space)
            } else {
                false
            }
        })
    {
        return;
    }
    let Some(elements) = bounded_elements(body) else { return };
    let Some(rows) = sole_element(table, "tbody") else { return };
    let Some(row) = rows.children.borrow().iter()
        .find(|node| tag(node).is_some()).cloned().filter(|node| tag(node) == Some("tr"))
    else { return };
    let Some(card) = sole_element(&row, "td") else { return };
    if !has_attr(&card, "style") || !allowed_attrs(&card, CARD_ATTRIBUTES)
        || elements.iter().any(|node| !Rc::ptr_eq(node, &card) && has_attr(node, "style"))
    {
        return;
    }

    let Some(rules) = parse_stylesheets(stylesheets) else { return };
    let card_classes = class_names([&card]);
    let mut outside = class_names(core::iter::once(&root).chain(
        elements.iter().filter(|node| !Rc::ptr_eq(node, &card)),
    ));
    outside.extend(display_body_classes.iter().copied().map(String::from));
    if rules.layout.iter().any(|&class| !card_classes.contains(class) || outside.contains(class)) {
        return;
    }
    if has_text(label) {
        mark_prose(label);
    }
    if !super::white_paper::opts_into_dark_scheme(dirty) {
        return;
    }

    let Some(card_elements) = bounded_elements(&card) else { return };
    if card_elements.iter().skip(1).any(|node| {
        !tag(node).is_some_and(|name| TEXT_TAGS.contains(&name)) || !allowed_attrs(node, &[])
    }) || !has_text(&card) {
        return;
    }
    // App classes are appended after cleaning, but can still match sender CSS.
    let mut paper_classes = class_names([&root, body, table, &rows, &row].into_iter().chain(card_elements.iter()));
    paper_classes.extend(display_body_classes.iter().copied().map(String::from));
    if rules.paint.iter().all(|&class| !paper_classes.contains(class)) {
        super::neutral_paper::mark_inline_text_cell(&card);
    }
}

fn tag(node: &Handle) -> Option<&str> {
    match &node.data {
        NodeData::Element { name, .. } => Some(name.local.as_ref()),
        _ => None,
    }
}

fn first_tag(parent: &Handle, wanted: &str) -> Option<Handle> {
    parent.children.borrow().iter().find(|node| tag(node) == Some(wanted)).cloned()
}

fn sole_element(parent: &Handle, wanted: &str) -> Option<Handle> {
    let children = parent.children.borrow();
    let mut elements = children.iter().filter(|node| tag(node).is_some());
    let first = elements.next()?;
    (tag(first) == Some(wanted) && elements.next().is_none()).then(|| first.clone())
}

fn has_standard_doctype(document: &Handle) -> bool {
    document.children.borrow().iter().find_map(|node| match &node.data {
        NodeData::Doctype { name, public_id, system_id } => {
            Some(name.eq_ignore_ascii_case("html") && public_id.is_empty() && system_id.is_empty())
        }
        _ => None,
    }).unwrap_or(false)
}

fn with_attr<T>(node: &Handle, key: &str, read: impl FnOnce(&str) -> T) -> Option<T> {
    let NodeData::Element { attrs, .. } = &node.data else { return None };
    attrs.borrow().iter().find(|attr| attr.name.ns.as_ref().is_empty() && attr.name.local.as_ref() == key)
        .map(|attr| read(attr.value.as_ref()))
}

fn has_attr(node: &Handle, key: &str) -> bool {
    with_attr(node, key, |_| ()).is_some()
}

fn allowed_attrs(node: &Handle, extra: &[&str]) -> bool {
    let NodeData::Element { attrs, .. } = &node.data else { return false };
    attrs.borrow().iter().all(|attr| {
        let key = attr.name.local.as_ref();
        attr.name.ns.as_ref().is_empty() && (DOCUMENT_ATTRIBUTES.contains(&key) || extra.contains(&key))
    })
}

fn class_names<'a>(nodes: impl IntoIterator<Item = &'a Handle>) -> BTreeSet<String> {
    let mut names = BTreeSet::new();
    for node in nodes {
        with_attr(node, "class", |class| {
            names.extend(class.split(|ch: char| ch.is_ascii_whitespace() || ch == '\u{b}')
                .filter(|token| !token.is_empty()).map(String::from));
        });
    }
    names
}

fn bounded_elements(body: &Handle) -> Option<Vec<Handle>> {
    let mut stack = vec![body.clone()];
    let mut elements = Vec::new();
    let (mut nodes, mut text) = (0, 0);
    while let Some(node) = stack.pop() {
        nodes += 1;
        match &node.data {
            NodeData::Text { contents } => {
                let contents = contents.borrow();
                if contents.len() > 3 * (MAX_TEXT_CHARS - text) {
                    return None;
                }
                text += contents.encode_utf16().count();
                if text > MAX_TEXT_CHARS {
                    return None;
                }
            }
            NodeData::Element { .. } => {
                if with_attr(&node, "class", |class| class.encode_utf16().take(129).count() > 128)
                    .unwrap_or(false)
                {
                    return None;
                }
                elements.push(node.clone());
            }
            _ => {}
        }
        let children = node.children.borrow();
        if nodes + stack.len() + children.len() > MAX_NODES {
            return None;
        }
        stack.extend(children.iter().rev().cloned());
    }
    Some(elements)
}

fn has_text(root: &Handle) -> bool {
    let mut stack = vec![root.clone()];
    while let Some(node) = stack.pop() {
        if let NodeData::Text { contents } = &node.data {
            if contents.borrow().chars().any(|ch| !kotlin_whitespace(ch)) {
                return true;
            }
        }
        stack.extend(node.children.borrow().iter().cloned());
    }
    false
}

fn kotlin_whitespace(ch: char) -> bool {
    (ch.is_whitespace() && ch != '\u{85}') || matches!(ch, '\u{1c}'..='\u{1f}')
}

fn css_space(byte: u8) -> bool {
    matches!(byte, b' ' | b'\t' | b'\n' | b'\r' | 0x0c)
}

fn parse_stylesheets<'a>(stylesheets: &[&'a str]) -> Option<Rules<'a>> {
    // Admitted strings are ASCII, so byte and UTF-16 unit lengths coincide.
    let mut budget = MAX_CSS_CHARS;
    let patterns = Patterns::get()?;
    let mut rules = Rules::default();
    for &sheet in stylesheets {
        budget = budget.checked_sub(sheet.len())?;
        if sheet.bytes().any(|b| !(b' '..=b'~').contains(&b) && !css_space(b)) {
            return None;
        }
        let mut index = 0;
        while index < sheet.len() {
            if css_space(sheet.as_bytes()[index]) {
                index += 1;
                continue;
            }
            if let Some(layout) = match_at(&patterns.border, sheet, index)
                .or_else(|| match_at(&patterns.spacing, sheet, index))
            {
                rules.layout.insert(layout.get(1)?.as_str());
                index = layout.get(0)?.end();
                continue;
            }
            let paint = match_at(&patterns.paint, sheet, index)?;
            if !is_paint_only(paint.get(2)?.as_str(), patterns) {
                return None;
            }
            rules.paint.insert(paint.get(1)?.as_str());
            index = paint.get(0)?.end();
        }
    }
    Some(rules)
}

fn match_at<'a>(pattern: &Regex, source: &'a str, index: usize) -> Option<Captures<'a>> {
    let captures = pattern.captures_at(source, index)?;
    (captures.get(0)?.start() == index).then_some(captures)
}

fn is_paint_only(source: &str, patterns: &Patterns) -> bool {
    let source = source.trim();
    source.strip_suffix(';').unwrap_or(source).split(';').all(|declaration| {
        let Some((name, value)) = declaration.split_once(':') else { return false };
        let background = match name.trim().to_ascii_lowercase().as_str() {
            "background" | "background-color" => true,
            "color" => false,
            _ => return false,
        };
        let value = patterns.importance.replace(value.trim(), "");
        super::neutral_paper::is_neutral_stylesheet_color(&value, background).is_some()
    })
}
