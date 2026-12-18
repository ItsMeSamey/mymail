//! Two different operations: compact reply quoting of the original message,
//! and outgoing layout of an already allowlisted signature. Never interchange.
use super::{block, name};
use alloc::{format, string::String, vec, vec::Vec};
use core::cell::RefCell;
use html5ever::{
    parse_document, serialize, serialize::{SerializeOpts, TraversalScope},
    tendril::{StrTendril, TendrilSink},
};
use markup5ever_rcdom::{Handle, Node, NodeData, RcDom, SerializableHandle};

fn child(parent: &Handle, tag: &str) -> Option<Handle> {
    parent.children.borrow().iter().find(|node| name(node) == tag).cloned()
}

fn render(root: Handle, scope: TraversalScope) -> Option<String> {
    let mut bytes = Vec::new();
    serialize(&mut bytes, &SerializableHandle::from(root), SerializeOpts {
        scripting_enabled: false, traversal_scope: scope, ..Default::default()
    }).ok()?;
    String::from_utf8(bytes).ok()
}

fn indent(level: usize) -> Handle {
    let prefix = format!("\n{}", " ".repeat(level.min(30)));
    Node::new(NodeData::Text { contents: RefCell::new(StrTendril::from_slice(&prefix)) })
}

/// Compose exports indented block markup, including the implicit tbody of
/// malformed tables. Only introduce whitespace nodes in sanitized markup;
/// preserve inline runs and the exact contents of preformatted sections.
pub(super) fn format_clean(cleaned: String) -> String {
    if !cleaned.split('<').skip(1).any(|tail| {
        let tag = tail.split([' ', '>']).next().unwrap_or_default();
        block(tag)
    }) { return cleaned; }
    let dom = parse_document(RcDom::default(), Default::default()).one(cleaned.as_str());
    let Some(body) = child(&dom.document, "html").and_then(|root| child(&root, "body")) else {
        return cleaned;
    };
    let mut pending = vec![(body.clone(), 0usize)];
    while let Some((node, depth)) = pending.pop() {
        if name(&node) == "pre" { continue; }
        let mut children = node.children.borrow_mut();
        if children.is_empty() { continue; }
        let mut previous_block = false;
        let mut multiline = false;
        for (index, item) in core::mem::take(&mut *children).into_iter().enumerate() {
            let tag = name(&item);
            let is_block = block(tag);
            if (index != 0 && (is_block || previous_block))
                || (index == 0 && depth > 0 && block(name(&node)) && !tag.is_empty()) {
                children.push(indent(depth));
                multiline = true;
            }
            if !tag.is_empty() { pending.push((item.clone(), depth + 1)); }
            children.push(item);
            previous_block = is_block;
        }
        if depth > 0 && multiline { children.push(indent(depth - 1)); }
    }
    render(body, TraversalScope::ChildrenOnly(None)).unwrap_or(cleaned)
}

#[cfg(feature = "mime-structure")]
fn delimiter(text: &str) -> bool {
    let space = |c: char| matches!(c, ' ' | '\t'..='\r');
    text.trim_start_matches(space).strip_prefix("--")
        .and_then(|tail| tail.strip_prefix([' ', '\u{a0}']))
        .is_some_and(|tail| tail.chars().all(space))
}

// Each cursor points one past the current child. A delimiter may be inside
// inline wrappers, but an intervening text sibling always breaks a boundary.
#[cfg(feature = "mime-structure")]
fn boundary(path: &[(Handle, usize)], before: bool) -> Option<usize> {
    for (level, (parent, cursor)) in path.iter().enumerate().rev() {
        let side = if before { cursor.checked_sub(2) } else { Some(*cursor) };
        let children = parent.children.borrow();
        if let Some(sibling) = side.and_then(|i| children.get(i)) {
            return match name(sibling) {
                "br" => Some(level),
                tag if block(tag) => Some(path.len()),
                _ => None,
            };
        }
        if block(name(parent)) { return Some(path.len()); }
    }
    None
}

#[cfg(feature = "mime-structure")]
fn trim_body(body: &Handle) {
    let mut path = vec![(body.clone(), 0usize)];
    while let Some((parent, cursor)) = path.last_mut() {
        let node = parent.children.borrow().get(*cursor).cloned();
        let Some(node) = node else { path.pop(); continue; };
        *cursor += 1;
        if name(&node) == "blockquote" { continue; }
        if let NodeData::Text { contents } = &node.data {
            if !delimiter(&contents.borrow()) { continue; }
            let Some(line_break) = boundary(&path, true) else { continue; };
            if boundary(&path, false).is_none() { continue; }
            for (level, (ancestor, cursor)) in path.iter().enumerate().rev() {
                let keep = *cursor - 1 - usize::from(level == line_break);
                ancestor.children.borrow_mut().truncate(keep);
                if keep > 0 { break; }
            }
            break;
        }
        if !node.children.borrow().is_empty() { path.push((node, 0)); }
    }
}

#[cfg(feature = "mime-structure")]
pub fn strip_signature(html: &str) -> Option<String> {
    let mut options = html5ever::ParseOpts::default();
    options.tree_builder.scripting_enabled = false;
    let dom = parse_document(RcDom::default(), options).one(html);
    let root = child(&dom.document, "html")?;
    if let Some(body) = child(&root, "body") {
        let had_children = !body.children.borrow().is_empty();
        trim_body(&body);
        if had_children && body.children.borrow().is_empty() {
            root.children.borrow_mut().retain(|node| name(node) != "body");
        }
    }
    let mut output = String::new();
    crate::reader_extract::write_doctype(&dom.document, &mut output);
    output.push_str(&render(root, TraversalScope::IncludeNode)?);
    Some(output)
}

#[cfg(all(test, feature = "mime-structure"))]
mod tests {
    use super::*;

    #[test]
    fn quotation_survives_but_inline_delimiter_and_preceding_break_are_removed() {
        let html = "<blockquote>old<br>-- <br>old signature</blockquote><div>Hi<br><span>--&nbsp;</span><br>new signature</div>";
        assert_eq!(strip_signature(html).as_deref(), Some(
            "<html><head></head><body><blockquote>old<br>-- <br>old signature</blockquote><div>Hi</div></body></html>"
        ));
        assert_eq!(strip_signature("-- <br>only").as_deref(), Some("<html><head></head></html>"));
    }

    #[test]
    fn inline_text_is_not_a_signature_boundary() {
        let html = "<html><head></head><body>not <span>-- </span> a signature</body></html>";
        assert_eq!(strip_signature(html).as_deref(), Some(html));
    }

    #[test]
    fn outgoing_policy_retains_table_layout_but_rejects_hostless_network_urls() {
        use crate::html_conversion::sanitize_signature;
        assert_eq!(sanitize_signature("<table><tr><td>one</td></tr></table>"),
            "<table>\n <tbody>\n  <tr>\n   <td>one</td>\n  </tr>\n </tbody>\n</table>");
        assert_eq!(sanitize_signature("<a href='https:bad'>x</a><img src='http:bad'>"),
            "<a>x</a><img>");
    }
}
