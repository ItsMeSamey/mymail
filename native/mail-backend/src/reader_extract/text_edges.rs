//! Reader text gutters are applied only to text that reaches a physical page
//! edge. Keep artwork and sender-inset content in their authored boxes.
extern crate std;

use alloc::{collections::BTreeMap, string::String, vec::Vec};
use html5ever::{Attribute, QualName};
use markup5ever_rcdom::{Handle, Node, NodeData};
use regex::Regex;
use std::sync::LazyLock;

const GUTTER: &str = "var(--smallthings-email-text-edge-gutter, 0px)";
const LEFT: u8 = 1;
const RIGHT: u8 = 2;
const BOTH: u8 = LEFT | RIGHT;
const PROSE: &str = "data-email-reader-prose";
static ZERO: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\A0+(?:\.0+)?(?:px|em|rem|%)?\z").unwrap());
static SELECTOR: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"\A(?:[A-Za-z0-9_*-]+)?(?:[.#][A-Za-z0-9_-]+)*\z").unwrap());
static GEOMETRY: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?i-u)(?:^|;)\s*(?:padding|margin|border|width|inline-size|max-|min-|inset|float|display|position|direction|writing-mode|transform|text-indent|all\s*:|align-|justify-|grid|column|flex|gap|box-shadow)").unwrap()
});

fn tag(el: &Handle) -> &str {
    match &el.data { NodeData::Element { name, .. } => name.local.as_ref(), _ => "" }
}

fn with_attr<T>(el: &Handle, key: &str, f: impl FnOnce(Option<&str>) -> T) -> T {
    match &el.data {
        NodeData::Element { attrs, .. } => f(attrs.borrow().iter().find_map(|attr| {
            (attr.name.ns.as_ref().is_empty() && attr.name.local.as_ref() == key).then_some(attr.value.as_ref())
        })),
        _ => f(None),
    }
}

fn set_attr(el: &Handle, key: &str, value: &str) {
    if let NodeData::Element { attrs, .. } = &el.data {
        let mut attrs = attrs.borrow_mut();
        if let Some(attr) = attrs.iter_mut().find(|attr| attr.name.ns.as_ref().is_empty() && attr.name.local.as_ref() == key) {
            attr.value = value.into();
        } else {
            attrs.push(Attribute { name: QualName::new(None, "".into(), key.into()), value: value.into() });
        }
    }
}

fn elements(children: &[Handle]) -> impl Iterator<Item = &Handle> + Clone {
    children.iter().filter(|child| matches!(&child.data, NodeData::Element { .. }))
}

fn block(name: &str) -> bool {
    matches!(name, "body" | "p" | "div" | "h1" | "h2" | "h3" | "h4" | "h5" | "h6" | "td" | "th" | "blockquote")
}
fn inline(name: &str) -> bool {
    matches!(name, "a" | "b" | "br" | "cite" | "code" | "em" | "font" | "i" | "kbd" | "q" | "s" | "small" | "span" | "strong" | "sub" | "sup" | "u")
}
fn container(name: &str) -> bool {
    matches!(name, "table" | "tbody" | "thead" | "tfoot" | "tr" | "section" | "article")
}
fn cell(name: &str) -> bool { matches!(name, "td" | "th") }

fn class_whitespace(c: char) -> bool {
    matches!(c, ' ' | '\t' | '\n' | '\r' | '\x0c')
}

fn kotlin_whitespace(c: char) -> bool {
    (c.is_whitespace() && c != '\u{85}') || ('\u{1c}'..='\u{1f}').contains(&c)
}

fn regex_whitespace(c: char) -> bool {
    class_whitespace(c) || c == '\x0b'
}

// The selector grammar admits ASCII names only. Java's Unicode-insensitive
// token comparison also equates these four characters with ASCII letters.
fn class_eq(class: &str, ascii: &str) -> bool {
    let mut expected = ascii.bytes();
    class.chars().all(|c| {
        let folded = match c {
            '\u{130}' | '\u{131}' => b'i',
            '\u{17f}' => b's',
            '\u{212a}' => b'k',
            c if c.is_ascii() => (c as u8).to_ascii_lowercase(),
            _ => return false,
        };
        expected.next().is_some_and(|byte| folded == byte.to_ascii_lowercase())
    }) && expected.next().is_none()
}

fn contains_ignore_case(haystack: &str, needle: &str) -> bool {
    haystack.as_bytes().windows(needle.len()).any(|part| part.eq_ignore_ascii_case(needle.as_bytes()))
}
fn important_padding(css: &str) -> bool {
    css.contains('!') && contains_ignore_case(css, "padding")
}

struct Property { key: String, value: String }

fn properties(css: &str) -> Vec<Property> {
    let image_paint = contains_ignore_case(css, "url(") || contains_ignore_case(css, "gradient(");
    if !image_paint && !GEOMETRY.is_match(css) { return Vec::new(); }
    css.split(';').filter_map(|part| {
        let (key, value) = part.split_once(':').unwrap_or((part, ""));
        let key = key.trim_matches(kotlin_whitespace).to_lowercase();
        let image = image_paint && matches!(key.as_str(), "background" | "background-image");
        if key.is_empty() || !image && !GEOMETRY.is_match(&alloc::format!("{key}:")) { return None; }
        let value = value.split('!').next().unwrap_or("").trim_matches(kotlin_whitespace).to_lowercase();
        Some(Property { key, value })
    }).collect()
}

struct Rule<'a> {
    selector: &'a str,
    properties: std::rc::Rc<[Property]>,
    conditional: bool,
    important_padding: bool,
}

impl Rule<'_> {
    // CSS sources accepted by the reference's gate only contain a tag (or *)
    // and zero or more simple class/ID tests, with no combinators.
    fn matches(&self, el: &Handle, added_classes: &[&str]) -> bool {
        let mut remaining = self.selector;
        let end_tag = remaining.find(['.', '#']).unwrap_or(remaining.len());
        let target_tag = &remaining[..end_tag];
        if !matches!(target_tag, "" | "*") && !tag(el).eq_ignore_ascii_case(target_tag) { return false; }
        remaining = &remaining[end_tag..];
        while !remaining.is_empty() {
            let key = remaining.as_bytes()[0];
            remaining = &remaining[1..];
            let end = remaining.find(['.', '#']).unwrap_or(remaining.len());
            let value = &remaining[..end];
            let matches = if key == b'.' {
                added_classes.iter().flat_map(|classes| classes.split(class_whitespace)).any(|class| class_eq(class, value))
                    || with_attr(el, "class", |classes| classes.unwrap_or("").split(class_whitespace).any(|class| class_eq(class, value)))
            } else {
                with_attr(el, "id", |id| id == Some(value))
            };
            if !matches { return false; }
            remaining = &remaining[end..];
        }
        true
    }
}

enum CssRejection { Unsupported, InvalidSelector }

fn rules<'a>(sources: &[&'a str]) -> Result<Vec<Rule<'a>>, CssRejection> {
    fn read<'a>(mut source: &'a str, conditional: bool, rules: &mut Vec<Rule<'a>>) -> Result<(), CssRejection> {
        if source.contains("/*") || source.contains('\\') { return Err(CssRejection::Unsupported); }
        while !source.is_empty() {
            let Some((header, rest)) = source.split_once('{') else { return source.trim_matches(kotlin_whitespace).is_empty().then_some(()).ok_or(CssRejection::Unsupported); };
            let header = header.trim_matches(kotlin_whitespace);
            let mut close = rest.find('}').ok_or(CssRejection::Unsupported)?;
            let media = header.get(..7).is_some_and(|start| start.eq_ignore_ascii_case("@media ") || start.eq_ignore_ascii_case("@media("));
            if media {
                if conditional { return Err(CssRejection::Unsupported); }
                let mut next_open = rest.find('{');
                while let Some(open) = next_open.filter(|open| *open <= close) {
                    next_open = rest[open + 1..].find('{').map(|offset| open + 1 + offset);
                    close += 1 + rest[close + 1..].find('}').ok_or(CssRejection::Unsupported)?;
                }
                read(&rest[..close], true, rules)?;
            } else {
                let css = &rest[..close];
                if css.contains('{') || header.contains('}') || header.starts_with('@') { return Err(CssRejection::Unsupported); }
                let props = properties(css);
                if !props.is_empty() {
                    let props: std::rc::Rc<[Property]> = props.into();
                    for selector in header.split(',').map(|part| part.trim_matches(kotlin_whitespace)) {
                        if selector.is_empty() || selector.encode_utf16().count() > 96 || !SELECTOR.is_match(selector) || rules.len() >= 32 {
                            return Err(CssRejection::Unsupported);
                        }
                        // The regex gate is broader than JSoup's actual type-selector parser.
                        let tag = selector.split(['.', '#']).next().unwrap_or("");
                        if !matches!(tag, "" | "*") && !tag.as_bytes()[0].is_ascii_alphanumeric() {
                            return Err(CssRejection::InvalidSelector);
                        }
                        rules.push(Rule { selector, properties: props.clone(), conditional, important_padding: important_padding(css) });
                    }
                }
            }
            source = &rest[close + 1..];
        }
        Ok(())
    }
    let mut parsed = Vec::new();
    for source in sources { read(source, false, &mut parsed)?; }
    Ok(parsed)
}

struct TextBox {
    edges: u8,
    rtl: bool,
    full_width: bool,
    authored_margins: u8,
}

impl TextBox {
    fn new(edges: u8, rtl: bool) -> Self {
        Self { edges, rtl, full_width: false, authored_margins: 0 }
    }

    fn apply_rule(&mut self, rule: &Rule<'_>) {
        let (width, margins, rtl) = (self.full_width, self.authored_margins, self.rtl);
        self.apply(&rule.properties);
        if rule.conditional {
            self.full_width = width;
            self.authored_margins = margins;
            if self.rtl != rtl { self.edges = 0; }
            self.rtl = rtl;
        }
    }

    fn apply(&mut self, properties: &[Property]) {
        for Property { key, value } in properties {
            match key.as_str() {
                "width" | "inline-size" => {
                    if value == "100%" { self.full_width = true; } else { self.edges = 0; }
                }
                "direction" => match value.as_str() {
                    "rtl" => self.rtl = true,
                    "ltr" => self.rtl = false,
                    _ => self.edges = 0,
                },
                _ => {}
            }
        }
        let start = if self.rtl { RIGHT } else { LEFT };
        let end = BOTH ^ start;
        for Property { key, value } in properties {
            self.authored_margins |= match key.as_str() {
                "margin" | "margin-inline" => BOTH,
                "margin-left" => LEFT,
                "margin-right" => RIGHT,
                _ => 0,
            };
            if ZERO.is_match(value) { continue; }
            let side = |value: &str, edge| if ZERO.is_match(value) { 0 } else { edge };
            let mask = match key.as_str() {
                "margin" | "padding" => {
                    let mut parts = value.split(regex_whitespace).filter(|part| !part.is_empty());
                    let first = parts.next().unwrap_or("");
                    let right = parts.next().unwrap_or(first);
                    let left = parts.nth(1).unwrap_or(right);
                    side(left, LEFT) | side(right, RIGHT)
                }
                "padding-left" | "margin-left" | "border-left" | "border-left-width" => LEFT,
                "padding-right" | "margin-right" | "border-right" | "border-right-width" => RIGHT,
                "margin-inline-start" | "padding-inline-start" => start,
                "margin-inline-end" | "padding-inline-end" => end,
                "margin-inline" | "padding-inline" => {
                    let mut parts = value.split(regex_whitespace).filter(|part| !part.is_empty());
                    let first = parts.next().unwrap_or("");
                    side(first, start) | side(parts.next_back().unwrap_or(first), end)
                }
                "width" | "inline-size" | "border-collapse" | "direction" => 0,
                "display" if matches!(value.as_str(), "block" | "table" | "table-cell" | "table-row" | "table-row-group") => 0,
                key if key.ends_with("-top") || key.ends_with("-bottom") || key.contains("-block")
                    || key == "border-spacing" && value == "0px 0px" => 0,
                _ => BOTH,
            };
            self.edges &= !mask;
        }
    }
}

type CellEdges = BTreeMap<*const Node, u8>;

/// HTML parsing inserts row groups. Track occupancy through row spans so only
/// outer columns can inherit the corresponding physical edge.
fn exterior_cells(table: &Handle, rtl: bool) -> Option<CellEdges> {
    let mut ranges = Vec::new();
    let mut columns = 0;
    let mut inspected = 0;
    for group in elements(&table.children.borrow()) {
        if !matches!(tag(&group), "tbody" | "thead" | "tfoot") { return None; }
        let mut occupied_until = [0; 32];
        for (row_index, row) in elements(&group.children.borrow()).enumerate() {
            inspected += 1;
            if tag(&row) != "tr" || inspected > 192 { return None; }
            let mut column = 0;
            for el in elements(&row.children.borrow()) {
                inspected += 1;
                if inspected > 192 || !cell(tag(&el)) { return None; }
                while column < occupied_until.len() && occupied_until[column] > row_index {
                    column += 1;
                }
                let span = with_attr(el, "colspan", |part| part.unwrap_or("1").parse::<usize>().ok())?;
                let rows = with_attr(el, "rowspan", |part| part.unwrap_or("1").parse::<usize>().ok())?;
                if !(1..=occupied_until.len() - column).contains(&span) || rows > 65534 { return None; }
                let end = column + span;
                for slot in &mut occupied_until[column..end] {
                    if *slot > row_index { return None; }
                    *slot = if rows == 0 { usize::MAX } else { row_index + rows };
                }
                ranges.push((std::rc::Rc::as_ptr(el), column, end));
                column = end;
                columns = columns.max(column);
            }
        }
    }
    let first = if rtl { RIGHT } else { LEFT };
    Some(ranges.into_iter().map(|(el, start, end)| {
        (el, (if start == 0 { first } else { 0 }) | (if end == columns { BOTH ^ first } else { 0 }))
    }).collect())
}

struct Walk<'a, 's> {
    body: &'a Handle,
    rules: &'a [Rule<'s>],
    classes: &'a [&'s str],
    unstyled: bool,
    budget: i32,
    marks: Vec<(Handle, u8)>,
}
impl Walk<'_, '_> {
    fn visit_budget(&mut self) -> bool {
        self.budget -= 1;
        self.budget >= 0
    }

    fn is_text_run(&mut self, el: &Handle, depth: usize) -> bool {
        if depth > 24 || !self.visit_budget() { return false; }
        let mut text = false;
        for child in el.children.borrow().iter() {
            if !self.visit_budget() { return false; }
            match &child.data {
                NodeData::Text { contents } => {
                    text |= !contents.borrow().chars().all(|c| matches!(c, ' ' | '\t' | '\n' | '\r' | '\x0c'));
                }
                NodeData::Element { attrs, .. } => {
                    let name = tag(child);
                    if !inline(name)
                        || with_attr(child, "style", |css| GEOMETRY.is_match(css.unwrap_or("")))
                        || self.rules.iter().any(|rule| rule.matches(child, &[])) { return false; }
                    if name != "br" {
                        if self.unstyled && cell(tag(el)) && name == "span"
                            && child.children.borrow().is_empty() && attrs.borrow().is_empty() {
                            // An empty editor span supplies no ink but still costs a visit.
                            if depth + 1 > 24 || !self.visit_budget() { return false; }
                        } else {
                            if !self.is_text_run(child, depth + 1) { return false; }
                            text = true;
                        }
                    }
                }
                _ => {}
            }
        }
        text
    }

    fn classes_for(&self, el: &Handle) -> &[&str] {
        if std::rc::Rc::ptr_eq(el, self.body) { self.classes } else { &[] }
    }

    fn visit(&mut self, el: &Handle, edges: u8, rtl: bool, depth: usize, cell_edges: &CellEdges) {
        if edges == 0 || depth > 24 || !self.visit_budget() || with_attr(el, PROSE, |attr| attr.is_some()) { return; }
        let name = tag(el);
        if !block(name) && !container(name) { return; }
        let exposed = if cell(name) { edges & cell_edges.get(&std::rc::Rc::as_ptr(el)).copied().unwrap_or(0) } else { edges };
        if exposed == 0 { return; }
        let Some(rtl) = with_attr(el, "dir", |dir| match dir.unwrap_or("").to_ascii_lowercase().as_str() {
            "auto" => None, "ltr" => Some(false), "rtl" => Some(true), _ => Some(rtl),
        }) else { return; };
        let mut bounds = TextBox::new(exposed, rtl);
        match with_attr(el, "width", |width| width.map(|value| value == "100%")) {
            Some(false) => return,
            Some(true) => bounds.full_width = true,
            None => {}
        }
        let nonzero = |key| with_attr(el, key, |attr| attr.is_some_and(|value| !ZERO.is_match(value)));
        if nonzero("marginwidth") { return; }
        if nonzero("leftmargin") { bounds.edges &= !LEFT; }
        if nonzero("rightmargin") { bounds.edges &= !RIGHT; }
        for rule in self.rules {
            if rule.matches(el, self.classes_for(el)) { bounds.apply_rule(rule); }
        }
        with_attr(el, "style", |css| bounds.apply(&properties(css.unwrap_or(""))));
        if name == "blockquote" { bounds.edges &= bounds.authored_margins; }
        if bounds.edges == 0 || name == "table" && (!bounds.full_width || nonzero("cellspacing") || nonzero("border")) { return; }
        let nodes = el.children.borrow();
        let children = elements(&nodes);
        if self.budget < 0 || children.clone().take(self.budget as usize + 1).count() > self.budget as usize {
            self.budget = -1;
            return;
        }
        if block(name) && children.clone().all(|child| inline(tag(child))) && self.is_text_run(el, depth) {
            self.marks.push((el.clone(), bounds.edges));
            return;
        }
        let table_edges = if name == "table" {
            if nonzero("cellpadding") { return; }
            let Some(table_edges) = exterior_cells(el, bounds.rtl) else { return; };
            Some(table_edges)
        } else { None };
        for child in children {
            self.visit(child, bounds.edges, bounds.rtl, depth + 1, table_edges.as_ref().unwrap_or(cell_edges));
        }
    }
}

pub(super) fn mark(body: &Handle, sources: &[&str], display_classes: &[&str]) -> Result<(), ()> {
    if with_attr(body, PROSE, |attr| attr.is_some()) { return Ok(()); }
    let parent = body.parent.take();
    let root = parent.as_ref().and_then(|parent| parent.upgrade());
    body.parent.set(parent);
    let Some(root) = root else { return Ok(()); };
    let rules = match rules(sources) {
        Ok(parsed) => parsed,
        Err(CssRejection::Unsupported) => return Ok(()),
        Err(CssRejection::InvalidSelector) => return Err(()),
    };
    let mut root_box = TextBox::new(BOTH, with_attr(&root, "dir", |attr| attr.is_some_and(|value| value.eq_ignore_ascii_case("rtl"))));
    for rule in &rules {
        if rule.matches(&root, &[]) { root_box.apply_rule(rule); }
    }
    let mut walk = Walk {
        body, rules: &rules, classes: display_classes,
        unstyled: sources.iter().all(|source| source.trim_matches(kotlin_whitespace).is_empty()),
        budget: 384, marks: Vec::new(),
    };
    walk.visit(body, root_box.edges, root_box.rtl, 0, &CellEdges::new());
    if walk.budget < 0 { return Ok(()); }
    for (el, edges) in &walk.marks {
        set_attr(el, "data-email-reader-text-edge", match *edges { LEFT => "left", RIGHT => "right", _ => "both" });
        let css = with_attr(el, "style", |css| String::from(css.unwrap_or("")));
        if !important_padding(&css) && !rules.iter().any(|rule| rule.important_padding && rule.matches(el, walk.classes_for(el))) {
            continue;
        }
        // An authored important zero reset can otherwise beat the reader's
        // stylesheet. Retain the sender's padding on the non-flush side.
        let mut style = String::from(css.trim_end_matches(kotlin_whitespace).trim_end_matches(';'));
        for (edge, property) in [(LEFT, ";padding-left:"), (RIGHT, ";padding-right:")] {
            if *edges & edge != 0 {
                style.push_str(property);
                style.push_str(GUTTER);
                style.push_str("!important");
            }
        }
        set_attr(el, "style", &style);
    }
    Ok(())
}
