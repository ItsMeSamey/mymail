//! Offline text for a selected message. No base-URL resolution, image
//! requests, script execution, external CSS, or link activation.
use super::{attribute, cascade::*, name, newline, normalized_text, block, Handle, NodeData, RcDom};
use alloc::{collections::BTreeMap, rc::Rc, string::String, vec, vec::Vec};
use core::ops::Range;
use html5ever::{parse_document, tendril::{StrTendril, TendrilSink}};

#[derive(Default)]
pub struct Readable {
    pub text: String,
    /// UTF-16 ranges for Android TextView, exclusive at both endpoints.
    pub links: Vec<(Range<usize>, String)>,
}

pub(super) type Variables = BTreeMap<Rc<str>, Rc<str>>;
#[derive(Clone, Copy, Default)]
struct Context { omit: bool, hidden: bool, body: bool, pre: bool }

pub(super) fn resolve<'a>(mut value: &'a str, vars: &'a Variables) -> Option<&'a str> {
    for depth in 0..=6 {
        if !value.get(..4).is_some_and(|s| s.eq_ignore_ascii_case("var(")) { return Some(value.trim()); }
        if depth == 6 { break; }
        let args = value[4..].strip_suffix(')')?;
        let (key, fallback) = args.split_once(',').unwrap_or((args, ""));
        value = if let Some(v) = vars.get(key.trim()) { v } else { fallback.trim() };
    }
    None
}

fn context(node: &Handle, rules: &Declarations, vars: &Variables, parent: Context) -> Context {
    let prop = |key: &str| rules.get(key).and_then(|(_, v)| resolve(v, vars));
    let hidden = match prop("visibility") {
        Some("visible" | "initial") => false,
        Some("hidden" | "collapse") => true,
        _ => parent.hidden,
    };
    let display = prop("display");
    let transparent = display != Some("contents") && prop("opacity")
        .and_then(|v| v.strip_suffix('%').unwrap_or(v).trim().parse::<f64>().ok()).is_some_and(|v| v <= 0.);
    Context {
        omit: display == Some("none") || transparent || attribute_is(node, "hidden", |_| true) ||
            matches!(name(node), "head" | "script" | "style" | "template") ||
            hidden && !node.children.borrow().iter().any(|n| !name(n).is_empty()),
        hidden, body: parent.body || name(node) == "body", pre: parent.pre || name(node) == "pre",
    }
}

pub(super) fn allowed(href: &str) -> bool {
    href.split_once(':').is_some_and(|(scheme, _)| ["http", "https", "mailto", "tel"].iter()
        .any(|s| s.eq_ignore_ascii_case(scheme))) && !href.chars().any(char::is_control)
}

fn white(c: char) -> bool {
    c.is_whitespace() && c != '\u{85}' || matches!(c, '\u{1c}'..='\u{1f}')
}

/// Passive swipe and press previews need no link targets or Android spans.
/// MailCraft keeps hidden text out of the displayed blocks and never fetches images.
pub fn preview(source: &str) -> String {
    use mailcraft_html::{Block, BlockKind};
    fn passive(blocks: &mut [Block]) {
        for block in blocks {
            for span in &mut block.spans {
                span.link = None;
            }
            if let BlockKind::Table(table) = &mut block.kind {
                for cell in table.rows.iter_mut().flat_map(|row| &mut row.cells) {
                    passive(&mut cell.blocks);
                }
            }
        }
    }
    let mut blocks = mailcraft_html::parse_text(source);
    passive(&mut blocks);
    let mut text = mailcraft_html::blocks_to_text(&blocks);
    // Bound platform line layout to the first screenfuls. The selected
    // document always receives the full source independently.
    if let Some((end, _)) = text.char_indices().nth(8192) {
        text.truncate(end);
        text.push('…');
    }
    text
}

#[cfg(test)]
#[test]
fn passive_preview_keeps_unicode_without_exposing_hidden_content_or_link_destinations() {
    let text = preview("<p hidden>hidden</p><p>☕ <a href='https://example.org/secret'>receipt</a></p>");
    assert!(text.contains("☕") && text.contains("receipt"));
    assert!(!text.contains("hidden") && !text.contains("secret"));
    let long = preview(&"🌿".repeat(9000));
    assert_eq!(long.chars().count(), 8193);
    assert!(long.ends_with('…'));
}

pub fn prepare(source: &str, mut poll: impl FnMut() -> bool) -> Option<Readable> {
    let mut options = html5ever::ParseOpts::default();
    options.tree_builder.scripting_enabled = false;
    let mut parser = parse_document(RcDom::default(), options);
    let mut rest = source;
    while !rest.is_empty() {
        if !poll() { return None; }
        let mut n = rest.len().min(8192);
        while !rest.is_char_boundary(n) { n -= 1; }
        parser.process(StrTendril::from_slice(&rest[..n]));
        rest = &rest[n..];
    }
    let dom = parser.finish();
    let (mut styles, _) = cascade(&index(&dom.document, &mut poll)?, true, &mut poll)?;
    let mut out = Readable::default();
    let mut vars = Variables::new();
    let mut undo = Vec::new();
    let mut anchor = None;
    let mut ix = 0;
    // Traverse the identical preorder as index(), even for hidden subtrees.
    // A frame restores only the inherited variables touched by this element.
    let mut stack = vec![(dom.document.clone(), Context::default(), None::<usize>)];
    while let Some((node, parent, exit)) = stack.pop() {
        let tag = name(&node);
        if let Some(boundary) = exit {
            while undo.len() > boundary {
                let (key, prior) = undo.pop()?;
                if let Some(v) = prior { vars.insert(key, v); } else { vars.remove(&key); }
            }
            if parent.omit || !parent.body { continue; }
            if tag == "a" {
                if let (Some(start), Some(href)) = (anchor.take(), attribute(&node, "href").filter(|v| allowed(v))) {
                    if start == out.text.len() { out.text.push_str(&href); }
                    out.links.push((start..out.text.len(), href));
                }
            }
            if block(tag) { newline(&mut out.text); }
            continue;
        }
        if let NodeData::Text { contents } = &node.data {
            if parent.body && !parent.hidden && !parent.omit {
                let raw = contents.borrow();
                if parent.pre { out.text.push_str(&raw); }
                else {
                    let text = normalized_text(&raw);
                    if out.text.is_empty() || out.text.ends_with(white) { out.text.push_str(text.trim_start_matches(white)); }
                    else { out.text.push_str(&text); }
                }
            }
            continue;
        }
        if tag.is_empty() && !matches!(node.data, NodeData::Document) { continue; }
        if ix % 256 == 0 && !poll() { return None; }
        let boundary = undo.len();
        let here = if parent.omit { parent } else {
            let rules = resolve_rules(&mut styles, ix, &node, true);
            for (key, (_, value)) in &rules {
                if key.starts_with("--") && vars.get(key) != Some(value) {
                    undo.push((key.clone(), vars.insert(key.clone(), value.clone())));
                }
            }
            context(&node, &rules, &vars, parent)
        };
        ix += 1;
        if here.body && !here.omit {
            if block(tag) || tag == "br" { newline(&mut out.text); }
            match tag {
                "li" => out.text.push_str("• "),
                "img" => { attribute_is(&node, "alt", |s| { out.text.push_str(s); true }); }
                "a" => anchor = Some(out.text.len()),
                _ => {}
            }
        }
        stack.push((node.clone(), here, Some(boundary)));
        stack.extend(node.children.borrow().iter().rev().map(|c| (c.clone(), here, None)));
    }
    while out.text.ends_with('\n') { out.text.pop(); }
    // Convert nonoverlapping byte ranges in one forward pass, never by
    // rescanning the entire message prefix for every link.
    let (mut cursor, mut units) = (0, 0);
    out.links.retain_mut(|(span, _)| {
        let end = span.end.min(out.text.len());
        if span.start < cursor || span.start >= end { return false; }
        units += out.text[cursor..span.start].encode_utf16().count();
        let start = units;
        units += out.text[span.start..end].encode_utf16().count();
        cursor = end;
        *span = start..units;
        true
    });
    poll().then_some(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn css_siblings_variable_scopes_and_visibility_exceptions() {
        let doc = concat!("<style>:root{--mute:0}p.preview{opacity:var(--mute)}",
            ".show{opacity:1!important}div > span + span{display:none}</style>",
            "<p class=preview>Hidden</p><p class='preview show'>Visible</p>",
            "<div style='visibility:hidden'>Ignored<span style='visibility:visible'>First</span>",
            "<span style='visibility:visible'>Second</span></div>",
            "<script>ignored()</script><template>inert</template><p hidden>hidden</p>");
        assert_eq!(prepare(doc, || true).unwrap().text, "Visible\nFirst");
    }
    #[test]
    fn links_are_utf16_scoped_and_untrusted_schemes_stay_plain() {
        let result = prepare(concat!("🙂<a href='https://example.invalid'>A🙂</a>",
            "<a href='file:///local'>file</a><a href='intent:go'>intent</a>",
            "<a href='/relative'>path</a><a href='tel:12&#10;3'>call</a><a href='mailto:x@y'></a>"),
            || true).unwrap();
        assert_eq!(result.text, "🙂A🙂fileintentpathcallmailto:x@y");
        assert_eq!(result.links, vec![(2..5, "https://example.invalid".into()), (23..33, "mailto:x@y".into())]);
    }
    #[test]
    fn preformatted_alt_and_cancellation() {
        let text = prepare("<pre> a  b\n  c</pre><ul><li><img alt='logo'></li></ul>", || true).unwrap();
        assert_eq!(text.text, " a  b\n  c\n• logo");
        assert!(prepare(&"a".repeat(8193), || false).is_none());
    }
}
