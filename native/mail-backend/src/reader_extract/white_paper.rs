//! Bounded recognition of plain text cells that can use the dark reader palette.
extern crate std;

use alloc::{collections::{BTreeMap, BTreeSet}, rc::Rc, vec::Vec};
use html5ever::{namespace_url, ns, Attribute, QualName};
use markup5ever_rcdom::{Handle, NodeData};
use regex::Regex;
use std::sync::LazyLock;

use super::neutral_paper::is_neutral_stylesheet_color;

const PAPER: &str = "data-email-reader-white-paper";
const INK: &str = "data-email-reader-ink";
const NEUTRAL: &str = "data-email-reader-neutral";
const PROSE: &str = "data-email-reader-prose";
const COMMON: &[&str] = &["class", "id", "dir", "lang"];
const CELL_LAYOUT: &[&str] = &[
    "align", "valign", "width", "height", "colspan", "rowspan", "cellpadding", "cellspacing", "border",
];

static LETTER_OR_DIGIT: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"[\p{L}\p{Nd}]").unwrap());
static WHITE_PAINT: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i-u)\Abackground(?:-color)?[\x09-\x0d ]*:[\x09-\x0d ]*(?:white|#fff(?:fff)?)[\x09-\x0d ]*;?\z").unwrap()
});
static DARK_SCHEME: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"(?i-u)\A(?:light[\x09-\x0d ]+dark|dark[\x09-\x0d ]+light)\z").unwrap());

fn tag(node: &Handle) -> Option<&str> {
    match &node.data {
        NodeData::Element { name, .. } => Some(name.local.as_ref()),
        _ => None,
    }
}

fn element_child(node: &Handle, name: &str) -> Option<Handle> {
    node.children.borrow().iter().find(|node| tag(node) == Some(name)).cloned()
}

fn attrs_match(node: &Handle, allow: impl Fn(&str) -> bool) -> bool {
    match &node.data {
        NodeData::Element { attrs, .. } => attrs.borrow().iter().all(|attr| allow(attr.name.local.as_ref())),
        _ => false,
    }
}

fn attr<T>(node: &Handle, key: &str, action: impl FnOnce(Option<&str>) -> T) -> T {
    match &node.data {
        NodeData::Element { attrs, .. } => action(attrs.borrow().iter().find(|attr| {
            attr.name.local.as_ref() == key
        }).map(|attr| attr.value.as_ref())),
        _ => action(None),
    }
}

fn set_attr(node: &Handle, key: &str, value: &str) {
    if let NodeData::Element { attrs, .. } = &node.data {
        let mut attrs = attrs.borrow_mut();
        if let Some(old) = attrs.iter_mut().find(|attr| attr.name.local.as_ref() == key) {
            old.value = value.into();
        } else {
            attrs.push(Attribute { name: QualName::new(None, ns!(), key.into()), value: value.into() });
        }
    }
}

fn structural_attr(key: &str) -> bool {
    COMMON.contains(&key) || CELL_LAYOUT.contains(&key)
}

fn utf16_len(value: &str) -> usize {
    value.encode_utf16().count()
}

// Kotlin's isWhitespace combines Java isWhitespace and isSpaceChar.
fn space(c: char) -> bool {
    (c.is_whitespace() && c != '\u{85}') || matches!(c, '\u{1c}'..='\u{1f}')
}

fn trim(value: &str) -> &str {
    value.trim_matches(space)
}

fn is_white(value: &str) -> bool {
    value.eq_ignore_ascii_case("white")
        || value.eq_ignore_ascii_case("#fff")
        || value.eq_ignore_ascii_case("#ffffff")
}

pub(super) fn opts_into_dark_scheme(dirty: &Handle) -> bool {
    let Some(head) = element_child(dirty, "html").and_then(|html| element_child(&html, "head")) else {
        return false;
    };
    let children = head.children.borrow();
    if children.len() > 64 {
        return false;
    }
    let mut opted_in = false;
    for meta in children.iter().filter(|node| tag(node) == Some("meta")) {
        if !attr(meta, "name", |v| v.is_some_and(|v| v.eq_ignore_ascii_case("color-scheme"))) {
            continue;
        }
        if opted_in || !attrs_match(meta, |key| matches!(key, "name" | "content"))
            || !attr(meta, "content", |v| v.is_some_and(|v| utf16_len(v) <= 64 && DARK_SCHEME.is_match(trim(v))))
        {
            return false;
        }
        opted_in = true;
    }
    opted_in
}

fn is_white_cell(node: &Handle) -> bool {
    if !matches!(tag(node), Some("td" | "th")) || !attr(node, INK, |ink| ink == Some("black"))
        || !attrs_match(node, |key| structural_attr(key) || matches!(key, "style" | "bgcolor" | INK))
        || !attr(node, "border", |v| v.is_none() || v == Some("0"))
    {
        return false;
    }
    let hint = attr(node, "bgcolor", |hint| hint.map(|v| utf16_len(v) <= 64 && is_white(trim(v))));
    if hint == Some(false) {
        return false;
    }
    attr(node, "style", |inline| {
        let inline = inline.unwrap_or_default();
        if utf16_len(inline) > 64 {
            false
        } else if trim(inline).is_empty() {
            hint.is_some()
        } else {
            WHITE_PAINT.is_match(trim(inline))
        }
    })
}

fn unpainted_ancestor(node: &Handle) -> bool {
    matches!(tag(node), Some("body" | "div" | "table" | "thead" | "tbody" | "tfoot" | "tr" | "td" | "th"))
        && attrs_match(node, structural_attr)
        && attr(node, "border", |v| v.is_none() || v == Some("0"))
}

fn small_whitespace(node: &Handle) -> bool {
    match &node.data {
        NodeData::Text { contents } => {
            let text = contents.borrow();
            text.len() <= 128 && text.bytes().all(|b| matches!(b, b' ' | b'\t' | b'\r' | b'\n' | 0x0c))
        }
        _ => false,
    }
}

fn sole_child(node: &Handle, name: &str) -> Option<Handle> {
    let children = node.children.borrow();
    if !(1..=3).contains(&children.len()) {
        return None;
    }
    let mut found = None;
    for child in children.iter().filter(|child| !small_whitespace(child)) {
        if found.is_some() || tag(child) != Some(name) {
            return None;
        }
        found = Some(child.clone());
    }
    found
}

fn single_column_rows(body: &Handle) -> Option<Handle> {
    if !attrs_match(body, |key| matches!(key, "dir" | "lang")) {
        return None;
    }
    let table = sole_child(body, "table")?;
    if !attr(&table, "width", |v| v == Some("100%"))
        || !attr(&table, "cellpadding", |v| v == Some("0"))
        || !attr(&table, "cellspacing", |v| v == Some("0"))
        || !attrs_match(&table, |key| matches!(key, "width" | "cellpadding" | "cellspacing" | "dir" | "lang"))
    {
        return None;
    }
    let rows = sole_child(&table, "tbody")?;
    if !attrs_match(&rows, |_| false) || !(1..=64).contains(&rows.children.borrow().len()) {
        return None;
    }
    for row in rows.children.borrow().iter().filter(|node| !small_whitespace(node)) {
        if tag(row) != Some("tr") || !attrs_match(row, |_| false) {
            return None;
        }
        let cell = sole_child(row, "td")?;
        if !attrs_match(&cell, |key| matches!(key, "class" | "dir" | "lang")) {
            return None;
        }
    }
    Some(rows)
}

fn has_bare_text_paragraph(cell: &Handle) -> bool {
    let Some(paragraph) = sole_child(cell, "p") else { return false };
    if !attrs_match(&paragraph, |_| false) {
        return false;
    }
    let children = paragraph.children.borrow();
    if let [node] = children.as_slice() {
        if let NodeData::Text { contents } = &node.data {
            let text = contents.borrow();
            return utf16_len(&text) <= 256 && text.chars().any(|c| {
                c.len_utf16() == 1 && LETTER_OR_DIGIT.is_match(c.encode_utf8(&mut [0; 4]))
            });
        }
    }
    false
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Rule {
    PaintOnly,
    PaddedPaper,
    SenderPaint,
    Other,
}

impl Rule {
    fn neutral(self) -> bool {
        matches!(self, Self::PaintOnly | Self::PaddedPaper)
    }

    fn unpadded(self) -> bool {
        matches!(self, Self::PaintOnly | Self::SenderPaint)
    }
}

static CLASS_RULE: LazyLock<Regex> =
    LazyLock::new(|| Regex::new(r"\A\.([a-zA-Z][a-zA-Z0-9-]{0,63})\s*\{([^{}]{1,256})\}").unwrap());
static DARK_MEDIA: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i-u)\A@media\s*\(\s*prefers-color-scheme\s*:\s*dark\s*\)\s*\{").unwrap()
});
static PADDING: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?-u)\A(0|[0-9]{1,3}px)(?:\s+(0|[0-9]{1,3}px)(?:\s+(?:0|[0-9]{1,3}px)(?:\s+(0|[0-9]{1,3}px))?)?)?\z").unwrap()
});

fn cell_rule(declarations: &str) -> Option<Rule> {
    let mut has_horizontal_padding = false;
    let mut white_fill = None;
    let mut neutral_ink = None;
    let source = trim(declarations);
    for declaration in source.strip_suffix(';').unwrap_or(source).split(';') {
        let (property, value) = declaration.split_once(':')?;
        let value = trim(value);
        match trim(property).to_ascii_lowercase().as_str() {
            "background" | "background-color" => {
                if white_fill.is_some() {
                    return None;
                }
                is_neutral_stylesheet_color(value, true)?;
                white_fill = Some(is_white(value));
            }
            "color" => {
                if neutral_ink.is_some() {
                    return None;
                }
                neutral_ink = Some(is_neutral_stylesheet_color(value, false)?);
            }
            "padding" => {
                let padding = PADDING.captures(value)?;
                let right = padding.get(2).or_else(|| padding.get(1))?.as_str();
                let left = padding.get(3).map_or(right, |left| left.as_str());
                let nonzero = |value: &str| value.strip_suffix("px").unwrap_or(value).bytes().any(|b| b != b'0');
                has_horizontal_padding |= nonzero(left) || nonzero(right);
            }
            _ => return None,
        }
    }
    Some(if white_fill == Some(true) && neutral_ink == Some(true) {
        if has_horizontal_padding { Rule::PaddedPaper } else { Rule::PaintOnly }
    } else if has_horizontal_padding {
        Rule::Other
    } else {
        Rule::SenderPaint
    })
}

fn white_cell_classes(css: &str, keep_gutter_rules: bool) -> Option<BTreeMap<&str, Rule>> {
    if css.len() > 2048 || !css.bytes().all(|b| matches!(b, b' '..=b'~' | b'\t' | b'\n' | b'\r' | 0x0c)) {
        return None;
    }
    let mut source = trim(css);
    let mut names = BTreeSet::new();
    let mut paper = BTreeMap::new();
    let mut dark = false;
    while !source.is_empty() {
        if source.starts_with('@') && !dark {
            dark = true;
            source = source[DARK_MEDIA.find(source)?.end()..].trim_start_matches(space);
            continue;
        }
        if dark && source == "}" {
            break;
        }
        let rule = CLASS_RULE.captures(source)?;
        let name = rule.get(1)?.as_str();
        let kind = cell_rule(rule.get(2)?.as_str())?;
        if dark {
            let prior = paper.remove(name);
            if keep_gutter_rules && prior.is_some_and(Rule::unpadded) && kind.unpadded() {
                paper.insert(name, Rule::SenderPaint);
            }
        } else {
            if !names.insert(name) {
                return None;
            }
            if kind.neutral() {
                paper.insert(name, kind);
            }
        }
        source = source[rule.get(0)?.end()..].trim_start_matches(space);
    }
    if paper.is_empty() || (dark && source.is_empty()) { None } else { Some(paper) }
}

struct CellProof {
    element: Handle,
    image: Option<Handle>,
    rule: Rule,
    gutter_row: bool,
    safe: bool,
    has_text: bool,
}

struct Proof<'a> {
    classes: Option<BTreeMap<&'a str, Rule>>,
    gutter_rows: Option<Handle>,
    remaining_nodes: usize,
    remaining_text: usize,
    cells: Vec<CellProof>,
}

impl Proof<'_> {
    fn visit(&mut self, root: &Handle) -> Option<()> {
        let mut stack = Vec::new();
        let mut node = root.clone();
        loop {
            self.remaining_nodes = self.remaining_nodes.checked_sub(1)?;
            let rule = match &self.classes {
                None => is_white_cell(&node).then_some(Rule::PaintOnly),
                Some(classes) if matches!(tag(&node), Some("td" | "th")) && attrs_match(&node, structural_attr) => {
                    attr(&node, "class", |v| v.and_then(|v| classes.get(v).copied()))
                }
                Some(_) => None,
            };
            if let Some(rule) = rule {
                let gutter_row = self.gutter_rows.as_ref().is_some_and(|gutter| {
                    stack.iter().rev().nth(1).is_some_and(|(ancestor, _)| Rc::ptr_eq(ancestor, gutter))
                });
                let mut cell = CellProof {
                    element: node.clone(),
                    image: None,
                    rule,
                    gutter_row,
                    safe: true,
                    has_text: false,
                };
                if rule == Rule::SenderPaint {
                    if gutter_row && has_bare_text_paragraph(&node) {
                        self.cells.push(cell);
                    }
                } else {
                    self.inspect_cell(&node, &mut cell)?;
                    if cell.safe && cell.has_text {
                        self.cells.push(cell);
                    }
                }
            } else if unpainted_ancestor(&node)
                && (self.classes.is_none() || attr(&node, "class", |v| v.is_none()))
            {
                stack.push((node, 0));
            }
            match next_child(&mut stack) {
                Some(next) => node = next,
                None => return Some(()),
            }
        }
    }

    fn inspect_cell(&mut self, root: &Handle, cell: &mut CellProof) -> Option<()> {
        let mut stack = Vec::new();
        stack.push((root.clone(), 0));
        while let Some(node) = next_child(&mut stack) {
            if self.cell_child(&node, cell)? {
                stack.push((node, 0));
            }
        }
        Some(())
    }

    fn cell_child(&mut self, node: &Handle, cell: &mut CellProof) -> Option<bool> {
        self.remaining_nodes = self.remaining_nodes.checked_sub(1)?;
        if !cell.safe {
            return Some(false);
        }
        let class_sheet = self.classes.is_some();
        if let NodeData::Text { contents } = &node.data {
            if !cell.has_text {
                let text = contents.borrow();
                self.remaining_text = self.remaining_text.checked_sub(utf16_len(&text))?;
                cell.has_text = if class_sheet {
                    LETTER_OR_DIGIT.is_match(&text)
                } else {
                    text.chars().any(|c| !space(c))
                };
            }
        } else if class_sheet && tag(node) == Some("img") && cell.image.is_none()
            && attr(node, "src", |v| v.is_some_and(|src| {
                (5..=256).contains(&utf16_len(src))
                    && src.get(..4).is_some_and(|prefix| prefix.eq_ignore_ascii_case("cid:"))
            }))
            && attrs_match(node, |key| matches!(key, "src" | "alt" | "width" | "height"))
        {
            cell.image = Some(node.clone());
        } else if (class_sheet && tag(node) == Some("p") && attrs_match(node, |_| false))
            || (matches!(tag(node), Some("b" | "strong" | "i" | "em" | "span" | "br" | "small" | "sub" | "sup"))
                && attrs_match(node, |key| COMMON.contains(&key) && (!class_sheet || key != "class")))
        {
            // This wrapper does not contribute competing paint.
        } else {
            cell.safe = false;
            return Some(false);
        }
        Some(true)
    }
}

// Store only the active path; even very wide nodes cannot allocate an unbounded frontier.
fn next_child(stack: &mut Vec<(Handle, usize)>) -> Option<Handle> {
    while let Some((parent, index)) = stack.last_mut() {
        if let Some(child) = parent.children.borrow().get(*index).cloned() {
            *index += 1;
            return Some(child);
        }
        stack.pop();
    }
    None
}

pub(super) fn mark(
    dirty: &Handle,
    clean_body: &Handle,
    class_css: Option<&str>,
    allow_cell_gutter: bool,
    no_quirks: bool,
) {
    let mark_paint = opts_into_dark_scheme(dirty);
    let gutter_rows = allow_cell_gutter.then(|| single_column_rows(clean_body)).flatten();
    if !mark_paint && gutter_rows.is_none() {
        return;
    }
    let Some(root) = element_child(dirty, "html") else { return };
    if !attrs_match(&root, |key| COMMON.contains(&key)) {
        return;
    }
    let classes = if let Some(css) = class_css {
        if !no_quirks || attr(&root, "class", |v| v.is_some()) {
            return;
        }
        let Some(rules) = white_cell_classes(css, gutter_rows.is_some()) else { return };
        Some(rules)
    } else {
        None
    };
    let mut proof = Proof {
        remaining_nodes: if classes.is_none() { 2048 } else { 512 },
        remaining_text: 8192,
        classes,
        gutter_rows,
        cells: Vec::new(),
    };
    // Publish no optional markers if the bounded proof stopped partway through.
    if proof.visit(clean_body).is_none() {
        return;
    }
    let inset = proof.gutter_rows.as_ref().is_some_and(|rows| {
        let count = proof.cells.iter().filter(|cell| {
            cell.gutter_row && cell.image.as_ref().is_none_or(|image| attr(image, "width", |v| {
                v.is_some_and(|v| (1..=2).contains(&utf16_len(v)) && v.parse::<u8>().is_ok_and(|n| (1..=64).contains(&n)))
            }))
        }).count();
        count == rows.children.borrow().iter().filter(|node| tag(node).is_some()).count()
    });
    for cell in proof.cells {
        if proof.classes.is_none() {
            set_attr(&cell.element, PAPER, "");
        } else {
            if mark_paint && cell.rule.neutral() {
                set_attr(&cell.element, NEUTRAL, "paper");
                if let Some(image) = &cell.image {
                    set_attr(image, NEUTRAL, "white-matte");
                }
            }
            if inset && cell.gutter_row && cell.rule.unpadded() && cell.image.is_none() {
                if let Some(paragraph) = sole_child(&cell.element, "p") {
                    set_attr(&paragraph, PROSE, "");
                }
            }
        }
    }
}
