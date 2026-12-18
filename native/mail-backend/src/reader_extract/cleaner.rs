//! Structural HTML cleaning for the isolated mail reader. Sender CSS and
//! anchor destinations require the renderer's resource and activation policy.
extern crate std;
use alloc::{borrow::Cow, collections::BTreeSet, string::{String, ToString}, vec, vec::Vec};
use html5ever::{
    local_name, namespace_url, ns, parse_document, parse_fragment, serialize,
    serialize::{SerializeOpts, TraversalScope}, tendril::TendrilSink,
    tree_builder::{ElementFlags, NodeOrText::AppendNode, TreeSink},
    Attribute, ParseOpts, QualName,
};
use markup5ever_rcdom::{Handle, Node, NodeData, RcDom, SerializableHandle};
use url::Url;

const BODY_ATTRIBUTES: &[&str] = &[
    "id", "class", "dir", "lang", "style", "alink", "background", "bgcolor", "link", "text", "vlink",
    "marginwidth", "leftmargin", "rightmargin",
];
const GLOBAL_ATTRIBUTES: &[&str] = &["class", "style", "id", "dir", "hidden"];

pub(super) fn clean(html: &str) -> String {
    clean_with_policy(html, false, &[])
}

pub(super) fn clean_with_policy(html: &str, prose: bool, classes: &[&str]) -> String {
    clean_document(html, prose, classes, None, "")
}

/// For the isolated reader only. Prefix, head and classes come from app policy,
/// never from the sender. A present empty prefix still enables authored prose.
pub fn clean_for_display(
    html: &str, generated: bool, prefix: Option<&str>, head: &str, classes: &[&str],
) -> String {
    clean_document(html, !generated && prefix.is_some(), classes, prefix.filter(|_| generated), head)
}

fn parse_options() -> ParseOpts {
    let mut options = ParseOpts::default();
    options.tree_builder.scripting_enabled = false;
    options
}

fn clean_document(html: &str, prose: bool, classes: &[&str], prefix: Option<&str>, trusted_head: &str) -> String {
    clean_using(html, prose, classes, prefix, trusted_head, super::annotations::annotate)
}

fn clean_using(
    html: &str, prose: bool, classes: &[&str], prefix: Option<&str>, trusted_head: &str,
    annotate: impl FnOnce(&RcDom, &RcDom, bool, &[&str]) -> Result<(), super::annotations::AnnotationError>,
) -> String {
    let dirty = parse_document(RcDom::default(), parse_options()).one(html);
    let dirty_root = child_element(&dirty.document, "html");
    let dirty_head = dirty_root.as_ref().and_then(|root| child_element(root, "head"));
    let dirty_body = dirty_root.as_ref().and_then(|root| child_element(root, "body"));
    let base = document_base(&dirty.document);
    let make_clean = || {
        let cleaned = RcDom::default();
        let root = element(&cleaned, QualName::new(None, ns!(html), local_name!("html")),
            selected_attrs(dirty_root.as_ref(), |key, value| key == "class" && bounded_class(value)));
        let head = element(&cleaned, QualName::new(None, ns!(html), local_name!("head")), Vec::new());
        let body = element(&cleaned, QualName::new(None, ns!(html), local_name!("body")),
            selected_attrs(dirty_body.as_ref(), |key, _| BODY_ATTRIBUTES.contains(&key)));
        if let Some(doctype) = doctype(&dirty.document) {
            if let NodeData::Doctype { name, public_id, system_id } = &doctype.data {
                cleaned.append_doctype_to_document(name.clone(), public_id.clone(), system_id.clone());
            }
        }
        cleaned.append(&cleaned.document, AppendNode(root.clone()));
        cleaned.append(&root, AppendNode(head.clone()));
        cleaned.append(&root, AppendNode(body.clone()));
        if let Some(source) = dirty_body.as_ref() {
            copy_body(&cleaned, source, &body, base.as_ref());
        }
        (cleaned, root, head, body)
    };
    let (mut cleaned, mut root, mut head, mut body) = make_clean();
    if annotate(&dirty, &cleaned, prose, classes).is_err() {
        (cleaned, root, head, body) = make_clean();
    }
    if let Some(prefix) = prefix {
        append_trusted_head(&cleaned, &head, prefix);
    }
    if let Some(source) = dirty_head {
        copy_head(&cleaned, &source, &head);
    }
    append_trusted_head(&cleaned, &head, trusted_head);
    add_classes(&body, classes);
    serialize_display(&cleaned, root)
}

pub(crate) fn serialize_display(cleaned: &RcDom, root: Handle) -> String {
    let mut output = String::new();
    write_doctype(&cleaned.document, &mut output);
    let mut bytes = Vec::new();
    if serialize(&mut bytes, &SerializableHandle::from(root), SerializeOpts {
        scripting_enabled: false, traversal_scope: TraversalScope::IncludeNode, ..Default::default()
    }).is_err() {
        // Never publish partial markup or the uncleaned source.
        return String::new();
    }
    let Ok(shell) = String::from_utf8(bytes) else { return String::new() };
    // The projection's head-slot scanner admits precisely this one bounded
    // class attribute and rejects unescaped markup delimiters within it.
    const OPEN: &str = "<html class=\"";
    if let Some((class, tail)) = shell.strip_prefix(OPEN).and_then(|s| s.split_once('"')) {
        if class.contains(['<', '>']) {
            output.push_str(OPEN);
            output.push_str(&class.replace('<', "&lt;").replace('>', "&gt;"));
            output.push('"');
            output.push_str(tail);
            return output;
        }
    }
    if output.is_empty() { return shell; }
    output.push_str(&shell);
    output
}

fn child_element(parent: &Handle, tag: &str) -> Option<Handle> {
    parent.children.borrow().iter().find(|node| html_tag(node) == Some(tag)).cloned()
}

fn html_tag(node: &Handle) -> Option<&str> {
    match &node.data {
        NodeData::Element { name, .. } if name.ns == ns!(html) => Some(name.local.as_ref()),
        _ => None,
    }
}

fn selected_attrs(node: Option<&Handle>, include: impl Fn(&str, &str) -> bool) -> Vec<Attribute> {
    match node.map(|n| &n.data) {
        Some(NodeData::Element { attrs, .. }) => attrs.borrow().iter()
            .filter(|a| a.name.ns == ns!() && include(a.name.local.as_ref(), &a.value))
            .cloned().collect(),
        _ => Vec::new(),
    }
}

fn bounded_class(value: &str) -> bool {
    const LIMIT: usize = 512;
    if value.encode_utf16().take(LIMIT).count() >= LIMIT {
        return false;
    }
    // The bound includes the name and escaped UTF-16 value.
    let mut size = 8;
    let mut nonblank = false;
    for c in value.chars() {
        nonblank |= !kotlin_whitespace(c);
        size += match c {
            '&' => 5,
            '<' | '>' => 4,
            '"' | '\u{a0}' => 6,
            '\0'..='\u{1f}' if !matches!(c, '\t' | '\n' | '\r') => if c <= '\u{f}' { 5 } else { 6 },
            _ => c.len_utf16(),
        };
    }
    nonblank && size <= LIMIT
}

fn kotlin_whitespace(c: char) -> bool {
    (c.is_whitespace() && c != '\u{85}') || matches!(c, '\u{1c}'..='\u{1f}')
}

fn html_whitespace(c: char) -> bool {
    matches!(c, ' ' | '\t' | '\n' | '\r' | '\u{c}')
}

fn element(dom: &RcDom, name: QualName, attrs: Vec<Attribute>) -> Handle {
    dom.create_element(name, attrs, ElementFlags::default())
}

fn copy_text(dom: &RcDom, parent: &Handle, node: &Handle) {
    if let NodeData::Text { contents } = &node.data {
        // Keep adjacent text-node boundaries used by the reader proofs.
        dom.append(parent, AppendNode(Node::new(NodeData::Text { contents: contents.clone() })));
    }
}

fn allowed_body_tag(tag: &str) -> bool {
    matches!(tag,
        "a" | "area" | "b" | "blockquote" | "br" | "caption" | "center" | "cite" | "code" |
        "col" | "colgroup" | "dd" | "del" | "div" | "dl" | "dt" | "em" | "font" |
        "h1" | "h2" | "h3" | "h4" | "h5" | "h6" | "hr" | "i" | "img" | "ins" |
        "kbd" | "li" | "map" | "ol" | "p" | "pre" | "q" | "s" | "samp" | "small" | "span" |
        "strike" | "strong" | "style" | "sub" | "sup" | "table" | "tbody" | "td" | "tfoot" |
        "th" | "thead" | "title" | "tr" | "tt" | "u" | "ul" | "var"
    )
}

fn allowed_body_attrs(tag: &str) -> &'static [&'static str] {
    match tag {
        "a" => &["href", "title", "name"],
        "area" => &["shape", "coords", "href", "alt"],
        "blockquote" | "q" => &["cite"],
        "col" | "colgroup" => &["span", "width"],
        "div" => &["align"],
        "font" => &["color", "face", "size"],
        "img" => &["align", "alt", "height", "src", "title", "width", "usemap"],
        "map" => &["name"],
        "ol" => &["start", "type"],
        "ul" => &["type"],
        "table" => &["summary", "align", "background", "bgcolor", "border", "cellpadding", "cellspacing", "width"],
        "tr" => &["align", "background", "bgcolor", "valign"],
        "th" | "td" => &["abbr", "axis", "align", "background", "bgcolor", "colspan", "headers", "height",
            "nowrap", "rowspan", "scope", "valign", "width"],
        _ => &[],
    }
}

fn url_schemes(tag: &str, attribute: &str) -> Option<&'static [&'static str]> {
    match (tag, attribute) {
        ("img", "src") => Some(&["http", "https", "cid", "data"]),
        ("area", "href") | ("blockquote" | "q", "cite") => Some(&["http", "https"]),
        // All anchor schemes are retained; activation applies the reader's policy.
        _ => None,
    }
}

fn copy_body(dom: &RcDom, source: &Handle, destination: &Handle, base: Option<&Url>) {
    enum Work {
        Visit(Handle, Handle, Option<Handle>),
        InsertAnchor(Handle, Handle),
    }

    let mut pending = Vec::new();
    for node in source.children.borrow().iter().rev() {
        pending.push(Work::Visit(node.clone(), destination.clone(), None));
    }
    while let Some(work) = pending.pop() {
        let (node, parent, anchor_parent) = match work {
            Work::Visit(node, parent, anchor_parent) => (node, parent, anchor_parent),
            Work::InsertAnchor(node, parent) => { dom.append(&parent, AppendNode(node)); continue; }
        };
        let (destination, anchor_parent) = match &node.data {
            NodeData::Element { name, .. } => {
                let tag = name.local.as_ref();
                if html_tag(&node).is_some_and(allowed_body_tag) {
                    let attrs = selected_attrs(Some(&node), |key, _| {
                        GLOBAL_ATTRIBUTES.contains(&key) || allowed_body_attrs(tag).contains(&key) ||
                            (tag == "th" && key == "sorted")
                    }).into_iter().filter_map(|mut attr| {
                        if let Some(schemes) = url_schemes(tag, attr.name.local.as_ref()) {
                            let value = resolve_url(base, &attr.value)?;
                            if !scheme(&value).is_some_and(|s| schemes.iter().any(|v| v.eq_ignore_ascii_case(s))) {
                                return None;
                            }
                            attr.value = value.as_ref().into();
                        }
                        Some(attr)
                    }).collect();
                    let copied = element(dom, name.clone(), attrs);
                    if tag == "a" {
                        // Delay insertion so styles anywhere within the anchor
                        // can be inserted in front of it, in source order.
                        pending.push(Work::InsertAnchor(copied.clone(), parent.clone()));
                        (copied, Some(parent))
                    } else {
                        let target = if tag == "style" { anchor_parent.as_ref().unwrap_or(&parent) } else { &parent };
                        dom.append(target, AppendNode(copied.clone()));
                        (copied, anchor_parent)
                    }
                } else if (name.ns == ns!(html) && matches!(tag, "iframe" | "noembed" | "noframes" | "script" | "xmp"))
                    || (name.ns == ns!(svg) && tag == "script")
                {
                    // An unsafe tag cannot turn raw DataNode content into visible text.
                    continue;
                } else {
                    (parent, anchor_parent)
                }
            }
            NodeData::Text { .. } => { copy_text(dom, &parent, &node); continue; }
            _ => continue,
        };
        for child in node.children.borrow().iter().rev() {
            pending.push(Work::Visit(child.clone(), destination.clone(), anchor_parent.clone()));
        }
        // Jsoup traverses the children of disallowed template elements.
        // RcDom stores them in an auxiliary document fragment.
        if let NodeData::Element { template_contents, .. } = &node.data {
            if let Some(content) = template_contents.borrow().as_ref() {
                for child in content.children.borrow().iter().rev() {
                    pending.push(Work::Visit(child.clone(), destination.clone(), anchor_parent.clone()));
                }
            }
        }
    }
}

fn copy_head(dom: &RcDom, source: &Handle, destination: &Handle) {
    for child in source.children.borrow().iter() {
        match &child.data {
            NodeData::Element { name, attrs, .. } if html_tag(child).is_some_and(|tag| matches!(tag, "style" | "meta" | "base")) => {
                let attrs = attrs.borrow();
                if name.local == local_name!("meta") && attrs.iter().any(|a| {
                    a.name.ns == ns!() && a.name.local.as_ref() == "http-equiv" &&
                        a.value.trim_matches(kotlin_whitespace).eq_ignore_ascii_case("refresh")
                }) {
                    continue;
                }
                let attrs = attrs.iter().filter(|attr| {
                    let key: &str = attr.name.local.as_ref();
                    attr.name.ns == ns!() && !key.starts_with("on") && !key.starts_with("data-email-reader")
                }).cloned().collect();
                let copy = element(dom, name.clone(), attrs);
                dom.append(destination, AppendNode(copy.clone()));
                if name.local == local_name!("style") {
                    for style_child in child.children.borrow().iter() {
                        copy_text(dom, &copy, style_child);
                    }
                }
            }
            NodeData::Text { .. } => copy_text(dom, destination, child),
            // Unsafe head elements and their complete subtree are discarded.
            _ => {}
        }
    }
}

fn append_trusted_head(dom: &RcDom, head: &Handle, markup: &str) {
    if markup.is_empty() {
        return;
    }
    let fragment = parse_fragment(
        RcDom::default(), parse_options(),
        QualName::new(None, ns!(html), local_name!("head")), Vec::new(), false,
    ).one(markup);
    if let Some(root) = child_element(&fragment.document, "html") {
        dom.reparent_children(&root, head);
    }
}

fn add_classes(body: &Handle, classes: &[&str]) {
    let NodeData::Element { attrs, .. } = &body.data else { return; };
    if classes.is_empty() {
        return;
    }
    let mut attrs = attrs.borrow_mut();
    let old = attrs.iter().find(|a| a.name.local == local_name!("class"));
    let mut seen = BTreeSet::new();
    let mut names = Vec::new();
    let authored = old.into_iter().flat_map(|a| a.value.split(html_whitespace).filter(|name| !name.is_empty()));
    for name in authored.chain(classes.iter().copied()) {
        if seen.insert(name) {
            names.push(name);
        }
    }
    let value = names.join(" ").into();
    drop(names);
    drop(seen);
    if let Some(old) = attrs.iter_mut().find(|a| a.name.local == local_name!("class")) {
        old.value = value;
    } else {
        attrs.push(Attribute { name: QualName::new(None, ns!(), local_name!("class")), value });
    }
}

fn scheme(value: &str) -> Option<&str> {
    let (scheme, _) = value.split_once(':')?;
    let mut bytes = scheme.bytes();
    if bytes.next().is_some_and(|c| c.is_ascii_alphabetic()) &&
        bytes.all(|c| c.is_ascii_alphanumeric() || matches!(c, b'+' | b'-' | b'.'))
    {
        Some(scheme)
    } else {
        None
    }
}

fn resolve_url<'a>(base: Option<&Url>, raw: &'a str) -> Option<Cow<'a, str>> {
    let mut value = if raw.bytes().any(|b| b < b' ') {
        Cow::Owned(raw.chars().filter(|&c| c >= ' ').collect::<String>())
    } else {
        Cow::Borrowed(raw)
    };
    let trimmed = value.trim_matches(' ');
    if trimmed.len() != value.len() && scheme(trimmed).is_some_and(|s| {
        s.eq_ignore_ascii_case("http") || s.eq_ignore_ascii_case("https")
    }) {
        value = Cow::Owned(String::from(trimmed));
    }
    if let Some(protocol) = scheme(&value) {
        if !protocol.eq_ignore_ascii_case("http") && !protocol.eq_ignore_ascii_case("https") {
            return Some(value);
        }
        let (_, rest) = value.split_once(':')?;
        // WHATWG parsing alone also accepts hostless HTTP spellings.
        let explicit_host = rest.strip_prefix("//").is_some_and(|host| {
            host.as_bytes().first().is_some_and(|&b| !matches!(b, b'/' | b'?' | b'#' | b'\\'))
        });
        if explicit_host && Url::parse(&value).is_ok() {
            if protocol.bytes().any(|b| b.is_ascii_uppercase()) {
                return Some(Cow::Owned(protocol.to_ascii_lowercase() + ":" + rest));
            }
            return Some(value);
        }
        if !explicit_host && base.is_none_or(|b| !b.scheme().eq_ignore_ascii_case(protocol)) {
            return None;
        }
    }
    Some(Cow::Owned(base?.join(&value).ok()?.to_string()))
}

fn document_base(document: &Handle) -> Option<Url> {
    let mut pending = vec![document.clone()];
    while let Some(node) = pending.pop() {
        if html_tag(&node) == Some("base") {
            if let NodeData::Element { attrs, .. } = &node.data {
                if let Some(base) = attrs.borrow().iter().find(|attr| attr.name.ns == ns!() && attr.name.local.as_ref() == "href")
                    .and_then(|attr| resolve_url(None, &attr.value).and_then(|value| Url::parse(&value).ok()))
                {
                    return Some(base);
                }
            }
        }
        pending.extend(node.children.borrow().iter().rev().cloned());
        if let NodeData::Element { template_contents, .. } = &node.data {
            if let Some(content) = template_contents.borrow().as_ref() {
                pending.extend(content.children.borrow().iter().rev().cloned());
            }
        }
    }
    None
}

fn doctype(document: &Handle) -> Option<Handle> {
    document.children.borrow().iter().find(|node| matches!(&node.data, NodeData::Doctype { .. })).cloned()
}

pub(crate) fn write_doctype(document: &Handle, output: &mut String) {
    let Some(node) = doctype(document) else { return; };
    let NodeData::Doctype { name, public_id, system_id } = &node.data else { return; };
    let public = !public_id.trim_matches(html_whitespace).is_empty();
    let system = !system_id.trim_matches(html_whitespace).is_empty();
    output.push_str(if public || system { "<!DOCTYPE" } else { "<!doctype" });
    if !name.is_empty() {
        output.push(' ');
        output.push_str(name);
    }
    if public {
        output.push_str(" PUBLIC");
        push_doctype_identifier(output, public_id);
    } else if system {
        output.push_str(" SYSTEM");
    }
    if system {
        push_doctype_identifier(output, system_id);
    }
    output.push('>');
}

fn push_doctype_identifier(output: &mut String, value: &str) {
    let quote = if value.contains('"') { '\'' } else { '"' };
    output.push(' ');
    output.push(quote);
    output.push_str(value);
    output.push(quote);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejected_formatting_discards_the_entire_partially_annotated_tree() {
        let input = r#"<!DOCTYPE html><html><head><style>.card { color: navy }</style><script>unsafeHead()</script></head>
            <body dir="rtl" onclick="unsafe()"><p>First marker</p><script>unsafeBody()</script>
            <img src="cid:swatch"><p>Final marker</p></body></html>"#;
        let result = clean_using(input, true, &[], None, "", |_, cleaned, _, _| {
            let root = child_element(&cleaned.document, "html").unwrap();
            let body = child_element(&root, "body").unwrap();
            body.children.borrow_mut().clear();
            add_classes(&body, &["partial"]);
            Err(super::super::annotations::AnnotationError)
        });
        assert!(result.starts_with("<!doctype html>"));
        assert!(result.contains("<style>.card { color: navy }</style>"));
        assert!(result.contains("<body dir=\"rtl\"><p>First marker</p>"));
        assert!(result.contains("<img src=\"cid:swatch\"><p>Final marker</p>"));
        assert!(!result.contains("partial") && !result.contains("unsafe"));
    }

    #[test]
    #[should_panic(expected = "unrelated formatting error")]
    fn unrelated_failures_are_not_silently_reclassified_as_rejected_formatting() {
        clean_using("<p>Mail</p>", false, &[], None, "", |_, _, _, _| {
            panic!("unrelated formatting error")
        });
    }
}
