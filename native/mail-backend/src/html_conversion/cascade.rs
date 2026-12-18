//! Bounded, non-mutating selector cascade shared by reader projections.
//! Selector paths advance over preorder indices; descendant and sibling
//! combinators never recursively backtrack through a sender-controlled tree.
use super::{name, Handle, NodeData};
use alloc::{collections::BTreeMap, rc::Rc, string::String, vec, vec::Vec};

pub(super) struct Element {
    pub node: Handle,
    pub parent: Option<usize>,
    previous: Option<usize>,
}

pub(super) fn index(root: &Handle, poll: &mut impl FnMut() -> bool) -> Option<Vec<Element>> {
    let mut elements = Vec::new();
    let mut pending = vec![(root.clone(), None, 0usize)];
    let mut last = vec![None];
    while let Some((node, parent, depth)) = pending.pop() {
        if elements.len() % 512 == 0 && !poll() { return None; }
        let ix = elements.len();
        let previous = last[depth].replace(ix);
        last.truncate(depth + 1);
        last.push(None);
        pending.extend(node.children.borrow().iter().rev().filter(|n| !name(n).is_empty())
            .map(|n| (n.clone(), Some(ix), depth + 1)));
        elements.push(Element { node, parent, previous });
    }
    Some(elements)
}

pub(super) fn attribute_is(node: &Handle, key: &str, test: impl FnOnce(&str) -> bool) -> bool {
    let NodeData::Element { attrs, .. } = &node.data else { return false; };
    attrs.borrow().iter().find(|a| { let actual: &str = a.name.local.as_ref(); actual.eq_ignore_ascii_case(key) })
        .is_some_and(|a| test(&a.value))
}

fn atom(node: &Handle, mut part: &str) -> bool {
    while !part.is_empty() {
        if let Some(tail) = part.strip_prefix('[') {
            let Some((field, rest)) = tail.split_once(']') else { return false; };
            let (key, value) = field.split_once('=').map_or((field.trim(), None),
                |(key, s)| (key.trim(), Some(s.trim().trim_matches('"'))));
            if !attribute_is(node, key, |s| value.is_none_or(|v| s.trim().eq_ignore_ascii_case(v))) { return false; }
            part = rest;
            continue;
        }
        let marker = part.as_bytes()[0];
        let token = if matches!(marker, b'.' | b'#') { &part[1..] } else { part };
        let cut = token.find(['.', '#', '[']).unwrap_or(token.len());
        let value = &token[..cut];
        if value.is_empty() { return false; }
        let matched = match marker {
            b'#' => attribute_is(node, "id", |id| id == value),
            b'.' => attribute_is(node, "class", |s| s.split_ascii_whitespace().any(|c| c.eq_ignore_ascii_case(value))),
            _ => value == "*" || name(node).eq_ignore_ascii_case(value),
        };
        if !matched { return false; }
        part = &token[cut..];
    }
    true
}

pub(super) fn matches(elements: &[Element], selector: &str) -> Option<Vec<bool>> {
    let mut tail = if selector == ":root" { "html" } else { selector };
    if tail.is_empty() || tail.len() > 160 || !tail.bytes().all(|b| b.is_ascii_alphanumeric() ||
        b"_.*# >+~[]=\"/-".contains(&b)) { return None; }
    let mut result = vec![false; elements.len()];
    let mut combinator = 0;
    while !tail.is_empty() {
        let mut bracket = false;
        let split = tail.find(|c| match c {
            '[' => { bracket = true; false }
            ']' => { bracket = false; false }
            ' ' | '>' | '+' | '~' => !bracket,
            _ => false,
        }).unwrap_or(tail.len());
        if bracket || split == 0 { return None; }
        let part = &tail[..split];
        let mut reachable = vec![false; elements.len()];
        for (i, e) in elements.iter().enumerate() {
            let predecessor = if matches!(combinator, b'+' | b'~') { e.previous } else { e.parent };
            reachable[i] = combinator == 0 || predecessor.is_some_and(|p| result[p] ||
                matches!(combinator, b' ' | b'~') && reachable[p]);
        }
        for (i, e) in elements.iter().enumerate() {
            result[i] = reachable[i] && atom(&e.node, part);
        }
        tail = tail[split..].trim_start();
        if let Some(c) = tail.as_bytes().first().copied().filter(|c| matches!(*c, b'>' | b'+' | b'~')) {
            combinator = c;
            tail = tail[1..].trim_start();
            if tail.is_empty() { return None; }
        } else { combinator = b' '; }
    }
    Some(result)
}

pub(super) fn rules(css: &str, depth: u8, visit: &mut impl FnMut(&str, &str, bool)) {
    if depth > 6 || css.contains("/*") || css.contains('\\') { return; }
    let (mut start, mut opening, mut braces, mut quote) = (0, 0, 0usize, 0);
    for (i, c) in css.bytes().enumerate() {
        if quote != 0 {
            if quote == c { quote = 0; }
        } else if matches!(c, b'\'' | b'"') { quote = c; }
        else if c == b'{' { if braces == 0 { opening = i; } braces += 1; }
        else if c == b'}' {
            if braces == 0 { return; }
            braces -= 1;
            if braces > 0 { continue; }
            let selector = css[start..opening].trim();
            let props = &css[opening + 1..i];
            if ["@media", "@supports"].iter().any(|p| selector.get(..p.len()).is_some_and(|s| s.eq_ignore_ascii_case(p))) {
                rules(props, depth + 1, visit);
            } else if !selector.starts_with('@') && !selector.contains("html:not([data-email-reader])") && !props.contains('{') {
                visit(selector, props, depth != 0);
            }
            start = i + 1;
        }
    }
}

pub(super) type Declarations = BTreeMap<Rc<str>, (u32, Rc<str>)>;

// Preserve shorthand provenance through the cascade without inflating a
// declaration. Even inline !important ranks remain below 2^30.
pub(super) const BACKGROUND: u32 = 1 << 30;
pub(super) const RESET: u32 = 2 << 30;
pub(super) const PRIORITY: u32 = BACKGROUND - 1;
fn insert(map: &mut Declarations, key: Rc<str>, rank: u32, value: Rc<str>) {
    if map.get(&key).is_none_or(|(priority, _)| (*priority & PRIORITY) <= (rank & PRIORITY)) {
        map.insert(key, (rank, value));
    }
}

pub(super) fn declarations(css: &str, base: u32, readable: bool, out: &mut Declarations) {
    if css.is_empty() || css.encode_utf16().take(131073).count() > 131072 { return; }
    let units: Vec<_> = css.encode_utf16().collect();
    crate::reader_css::visit(&units, |[key, stop, start, end]| {
        let key: Rc<str> = if key < 0 {
            let name = crate::reader_css::PROPERTIES[(!key) as usize];
            if readable && !matches!(name, b"display" | b"visibility" | b"opacity" | b"font-size") { return; }
            core::str::from_utf8(name).unwrap_or("").into()
        } else { String::from_utf16_lossy(&units[key as usize..stop as usize]).into() };
        let (start, rank) = if start < 0 { (!start, base + 500_000_000) } else { (start, base) };
        let value: Rc<str> = String::from_utf16_lossy(&units[start as usize..end as usize]).into();
        match &*key {
            "background" | "all" => {
                if &*key == "all" { insert(out, "background-blend-mode".into(), rank, value.clone()); }
                let kind = if &*key == "all" { RESET } else { BACKGROUND };
                for k in ["background-color", "background-image", "background-size", "background-repeat",
                    "background-position-x", "background-position-y"] {
                    insert(out, k.into(), rank | kind, value.clone());
                }
            }
            "background-position" => {
                insert(out, "background-position-x".into(), rank, value.clone());
                insert(out, "background-position-y".into(), rank, value);
            }
            _ => insert(out, key, rank, value),
        }
    });
}

pub(super) fn sheet(node: &Handle) -> Option<String> {
    let mut css = String::new();
    for child in node.children.borrow().iter() {
        if let NodeData::Text { contents } = &child.data {
            let text = contents.borrow();
            if css.len() + text.len() > 3 * 131072 { return None; }
            css.push_str(&text);
        }
    }
    (css.encode_utf16().count() <= 131072).then_some(css)
}

// A matching rule costs one reference per element, not a copy of every
// declaration. Merge into a short-lived map only upon visiting that element.
type Styles = BTreeMap<usize, Vec<(u32, Rc<Declarations>)>>;

pub(super) fn resolve_rules(styles: &mut Styles, ix: usize, element: &Handle, readable: bool) -> Declarations {
    let mut map = Declarations::new();
    if let Some(rules) = styles.remove(&ix) {
        for (rank, rule) in rules {
            for (key, (priority, value)) in rule.iter() {
                insert(&mut map, key.clone(), *priority + rank, value.clone());
            }
        }
    }
    attribute_is(element, "style", |css| { declarations(css, 100_000_000, readable, &mut map); true });
    map
}

fn may_paint(css: &str) -> bool {
    css.contains("--") || ["background", "color", "all"].iter()
        .any(|s| css.as_bytes().windows(s.len()).any(|w| w.eq_ignore_ascii_case(s.as_bytes())))
}

pub(super) fn cascade(elements: &[Element], readable: bool, poll: &mut impl FnMut() -> bool) -> Option<(Styles, bool)> {
    let mut result = Styles::new();
    let (mut count, mut hits, mut cancelled, mut incomplete) = (0u32, 0, false, false);
    for e in elements {
        if hits > 48000 { break; }
        if name(&e.node) != "style" || attribute_is(&e.node, "type", |v| !v.is_empty() && !v.eq_ignore_ascii_case("text/css")) ||
            attribute_is(&e.node, "media", |v| v.trim().eq_ignore_ascii_case("print")) { continue; }
        let Some(css) = sheet(&e.node) else { incomplete = true; continue; };
        if attribute_is(&e.node, "media", |v| !matches!(v.trim().to_ascii_lowercase().as_str(), "" | "screen" | "all"))
            || css.contains("/*") || css.contains('\\') { incomplete = true; continue; }
        incomplete |= !readable && css.contains('@') && may_paint(&css);
        rules(&css, 0, &mut |selectors, props, conditional| {
            if count >= 256 && !readable && may_paint(props) { incomplete = true; }
            if conditional || cancelled || hits >= 48000 || count >= 256 { return; }
            let mut parsed = Declarations::new();
            declarations(props, 0, readable, &mut parsed);
            if parsed.is_empty() { return; }
            let parsed = Rc::new(parsed);
            for selector in selectors.split(',').map(str::trim) {
                if count >= 256 || hits > 48000 { break; }
                if !poll() { cancelled = true; return; }
                count += 1;
                let Some(targets) = matches(elements, selector) else {
                    incomplete |= !readable && may_paint(props);
                    continue;
                };
                let specificity = selector.matches('#').count() * 1024 + selector.matches(['.', '[', ':']).count() * 32 +
                    selector.split([' ', '>', '+', '~']).filter(|s| s.starts_with(|c: char| c.is_ascii_alphabetic())).count();
                let rank = specificity as u32 * 512 + count;
                for (i, _) in targets.iter().enumerate().filter(|(_, hit)| **hit) {
                    hits += 1;
                    if hits > 48000 { break; }
                    result.entry(i).or_default().push((rank, parsed.clone()));
                }
            }
        });
        if cancelled { return None; }
    }
    // Match the existing readable-mode overflow policy: retain direct facts.
    if hits > 48000 {
        if !readable { return None; }
        result.clear();
    }
    Some((result, incomplete))
}
