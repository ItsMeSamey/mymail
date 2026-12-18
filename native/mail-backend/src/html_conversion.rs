//! Shared composer/reader text conversion using HTML5 tree construction.
extern crate std;
use alloc::{borrow::Cow, format, string::{String, ToString}, vec, vec::Vec};
use self::std::{collections::{HashMap, HashSet}, sync::OnceLock};
use html5ever::{parse_document, tendril::TendrilSink};
use markup5ever_rcdom::{Handle, NodeData, RcDom};
use regex::Regex;
#[cfg(feature = "mime-structure")]
pub mod authored;
mod cascade;
#[cfg(feature = "mime-structure")]
#[path = "../../mail-renderer/src/row_policy.rs"]
mod row_policy;
pub mod readable;
mod signature;
#[cfg(feature = "mime-structure")]
pub use signature::strip_signature;

fn pattern(slot: &'static OnceLock<Regex>, source: &str) -> &'static Regex {
    slot.get_or_init(|| Regex::new(source).expect("static HTML conversion pattern"))
}
#[derive(Clone, Copy)]
enum Kind { Divider, Link, Signature }
#[derive(Clone, Copy)]
struct Modification { start: usize, end: usize, kind: Kind }
pub fn text_to_html_fragment(text: &str) -> String {
    let mut out = String::new();
    append_fragment(&mut out, text, false, false);
    out
}

fn links(text: &str) -> impl Iterator<Item = core::ops::Range<usize>> + '_ {
    static SCHEME: OnceLock<Regex> = OnceLock::new();
    pattern(&SCHEME, r"(?i)(?:^|[\t\n\x0B\x0C\r (<])((?:https?|rtsp):|(?:mailto|matrix|xmpp):)")
        .captures_iter(text)
        .filter_map(move |caps| {
            let start = caps.get(1)?.start();
            Some(start..uri_end(text, start)?)
        })
}

/// Composer spans are JVM UTF-16 offsets; anchors are UTF-8 byte intervals.
/// Advance by start (rather than end) for nested parentheses in URLs.
pub fn link_ranges(text: &str) -> Option<Vec<i32>> {
    let mut ranges = Vec::new();
    let (mut last, mut units) = (0, 0);
    for link in links(text) {
        units += text[last..link.start].encode_utf16().count();
        last = link.start;
        let end = units + text[link].encode_utf16().count();
        ranges.try_reserve(2).ok()?;
        ranges.push(i32::try_from(units).ok()?);
        ranges.push(i32::try_from(end).ok()?);
    }
    Some(ranges)
}

/// Reader callers can preserve spaces for a pre-wrapped container.
pub(crate) fn append_fragment(out: &mut String, text: &str, retain_whitespace: bool, span: bool) {
    static DIVIDER: OnceLock<Regex> = OnceLock::new();
    static SIGNATURE: OnceLock<Regex> = OnceLock::new();
    let mut plan: Vec<Modification> = pattern(&DIVIDER,
        r"(?:^|\n)(?:[\t\n\x0B\x0C\r ]*(?:[-=_]{3,}|(?:-{2,}[\t\n\x0B\x0C\r ]?(?:>[%8]|[%8]<)[\t\n\x0B\x0C\r ]?-{2,})+)[\t\n\x0B\x0C\r ]*(?:\n|$))+")
        .find_iter(text).map(|m| Modification { start:m.start(), end:m.end(), kind:Kind::Divider }).collect();
    plan.extend(links(text).map(|link| Modification {
        start: link.start, end: link.end, kind: Kind::Link,
    }));
    if let Some(m) = pattern(&SIGNATURE, r"(?m)^-- \r?$").find(text) {
        plan.push(Modification { start:m.start(), end:text.len(), kind:Kind::Signature });
    }
    plan.sort_by_key(|m| m.start);
    out.push_str(if span { "<span dir=\"auto\">" } else { "<div dir=\"auto\">" });
    let mut stack: Vec<Modification> = Vec::new();
    let mut at = 0;
    for item in plan {
        while stack.last().is_some_and(|outer| item.start >= outer.end) {
            let outer = stack.pop().unwrap();
            encoded(out, &text[at..outer.end], retain_whitespace);
            close(out, outer.kind); at = outer.end;
        }
        if item.start < at || stack.last().is_some_and(|outer| item.end > outer.end) { continue; }
        encoded(out, &text[at..item.start], retain_whitespace);
        match item.kind {
            Kind::Divider => { out.push_str("<hr>"); at = item.end; }
            Kind::Signature => { out.push_str("<div class='k9mail-signature'>"); at = item.start; stack.push(item); }
            Kind::Link => {
                out.push_str("<a href=\"");
                for c in text[item.start..item.end].chars() { match c {
                    '&' => out.push_str("&amp;"), '<' => out.push_str("&lt;"), '"' => out.push_str("&quot;"), _ => out.push(c),
                }}
                out.push_str("\">"); at = item.start; stack.push(item);
            }
        }
    }
    while let Some(outer) = stack.pop() {
        encoded(out, &text[at..outer.end], retain_whitespace);
        close(out, outer.kind); at = outer.end;
    }
    encoded(out, &text[at..], retain_whitespace);
    out.push_str(if span { "</span>" } else { "</div>" });
}
fn close(out: &mut String, kind: Kind) { out.push_str(match kind { Kind::Link => "</a>", Kind::Signature => "</div>", Kind::Divider => "" }); }
fn encoded(out: &mut String, text: &str, retain: bool) {
    let mut spaces = 0;
    for (index,c) in text.char_indices() {
        if !retain && c == ' ' {
            if index == 0 { out.push('\u{a0}'); } else { spaces += 1; }
            continue;
        }
        flush_spaces(out, spaces); spaces = 0;
        match c { '&' => out.push_str("&amp;"), '<' => out.push_str("&lt;"), '>' => out.push_str("&gt;"),
            '\r' => (), '\n' => out.push_str("<br>"), _ => out.push(c) }
    }
    flush_spaces(out, spaces);
}
fn flush_spaces(out: &mut String, count: usize) {
    if count > 0 { for _ in 1..count { out.push('\u{a0}'); } out.push(' '); }
}
fn uri_end(text: &str, start: usize) -> Option<usize> {
    static HTTP: OnceLock<Regex> = OnceLock::new();
    static GENERIC: OnceLock<Regex> = OnceLock::new();
    let tail = &text[start..];
    let http = tail.get(..5).is_some_and(|v| v.eq_ignore_ascii_case("http:")) ||
        tail.get(..6).is_some_and(|v| v.eq_ignore_ascii_case("https:")) ||
        tail.get(..5).is_some_and(|v| v.eq_ignore_ascii_case("rtsp:"));
    if !http {
        return pattern(&GENERIC, r"^[a-zA-Z][a-zA-Z0-9+.\-]*:(?://[a-zA-Z0-9\-._~%!$&'()*+,;=:\[\]@]*)?[a-zA-Z0-9\-._~%!$&'()*+,;=:@/]*(?:\?[a-zA-Z0-9\-._~%!$&'()*+,;=:@/?]*)?(?:#[a-zA-Z0-9\-._~%!$&'()*+,;=:@/?]*)?")
            .find(tail).map(|m| start + m.end());
    }
    let caps = pattern(&HTTP, r"(?i)^(?:https?|rtsp)://(?:[a-z0-9!$&'()*+,;=._~%:\-]+@)?([a-z0-9](?:[a-z0-9-]*[a-z0-9])*(?:\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])*)*|\[[a-f0-9:.]+\])(?::([0-9]{0,5}))?").captures(tail)?;
    if let Some(port) = caps.get(2) {
        if !port.as_str().is_empty() && port.as_str().parse::<u32>().ok()? > 65535 { return None; }
    }
    let host = caps.get(1)?.as_str();
    if host.starts_with('[') && host[1..host.len()-1].parse::<self::std::net::Ipv6Addr>().is_err() { return None; }
    let mut end = start + caps.get(0)?.end();
    for (marker, extra) in [(b'/', "/:@"), (b'?', ":@/?"), (b'#', ":@/?")] {
        if text.as_bytes().get(end) != Some(&marker) { continue; }
        end += 1;
        let mut percent: u8 = 0;
        while let Some(&c) = text.as_bytes().get(end) {
            if c.is_ascii_alphanumeric() { percent = percent.saturating_sub(1); }
            else if percent == 0 && (b"!$&'()*+,;=-._~".contains(&c) || extra.as_bytes().contains(&c)) {}
            else if percent == 0 && c == b'%' { percent = 2; }
            else { break; }
            end += 1;
        }
    }
    let parenthesized = start > 0 && text.as_bytes()[start-1] == b'(';
    while end > start {
        let c = text.as_bytes()[end-1];
        if parenthesized && c == b')' { end -= 1; break; }
        if text.as_bytes().get(end) == Some(&b'>') { break; }
        if b",;:'\"".contains(&c) || (b".?!".contains(&c) && (end == text.len() || text[end..].chars().next().is_some_and(char::is_whitespace))) { end -= 1; }
        else { break; }
    }
    Some(end)
}

/// Plain messages are grouped by quote depth before linkification. Joining a
/// quoted section first preserves line breaks, the common indent and signatures.
pub fn text_document(text: &[u16], pre: &str, border: &str) -> Option<String> {
    use core::fmt::Write;
    const COLORS: [&str; 5] = ["#729fcf", "#ad7fa8", "#8ae234", "#fcaf3e", "#e9b96e"];
    let mut out = String::new();
    out.try_reserve(text.len()).ok()?;
    out.push_str("<pre class=\"");
    out.push_str(&pre.replace('&', "&amp;").replace('"', "&quot;").replace('<', "&lt;"));
    out.push_str("\">");
    if !text.contains(&u16::from(b'>')) {
        append_fragment(&mut out, &String::from_utf16_lossy(text), true, false);
    } else {
        let spans = crate::email_sections::section_spans(text)?;
        let mut depth = 0usize;
        let mut group = String::new();
        let mut lines = spans.chunks_exact(3).peekable();
        let border = border.replace('&', "&amp;").replace('"', "&quot;").replace('<', "&lt;");
        while let Some(first) = lines.peek() {
            let next = first[0] as usize;
            let reserve = next.saturating_sub(depth).checked_mul(border.len().checked_add(112)?)?;
            out.try_reserve(reserve).ok()?;
            for _ in next..depth { out.push_str("</blockquote>"); }
            for level in depth..next {
                let color = COLORS.get(level).copied().unwrap_or("#ccc");
                write!(out, "<blockquote class=\"gmail_quote\" style=\"margin-bottom: 1ex; {border}: {color};\">").ok()?;
            }
            depth = next;
            group.clear();
            while let Some(line) = lines.next_if(|line| line[0] as usize == depth) {
                let range = line[1] as usize..line[2] as usize;
                group.extend(char::decode_utf16(text[range].iter().copied())
                    .map(|c| c.unwrap_or(char::REPLACEMENT_CHARACTER)));
            }
            append_fragment(&mut out, &group, true, false);
        }
        for _ in 0..depth { out.push_str("</blockquote>"); }
    }
    out.push_str("</pre>");
    Some(out)
}

/// HtmlToPlainText visitor semantics over an HTML5 parsed body.
pub fn html_to_text(html: &str) -> String {
    let mut options = html5ever::ParseOpts::default();
    options.tree_builder.scripting_enabled = false;
    let dom = parse_document(RcDom::default(), options).one(html);
    let mut pending = vec![dom.document.clone()];
    let mut body = None;
    let mut base = None;
    while let Some(node) = pending.pop() {
        if name(&node) == "body" { body = Some(node); break; }
        if name(&node) == "base" && base.is_none() {
            base = attribute(&node, "href").and_then(|href| url::Url::parse(&href).ok());
        }
        pending.extend(node.children.borrow().iter().rev().cloned());
    }
    let Some(body) = body else { return String::new(); };
    let mut output = String::new();
    let mut link_text: Option<String> = None;
    // Snapshot a monotonic count on entry. No subtree rescans for hasText
    // when deeply nested blocks close.
    let mut nonblank = 0usize;
    let mut traversal = vec![(body, None)];
    while let Some((node, entered)) = traversal.pop() {
        let tag = name(&node);
        if entered.is_none() {
            match &node.data {
                NodeData::Text { contents } => {
                    let raw = contents.borrow();
                    nonblank += usize::from(!raw.trim().is_empty());
                    let value = normalized_text(&raw);
                    append(&mut output, &value);
                    if let Some(link) = &mut link_text { link.push_str(&value); }
                }
                NodeData::Element { .. } if tag == "li" => { newline(&mut output); append(&mut output, "* "); }
                NodeData::Element { .. } if tag == "a" && attribute(&node,"href").is_some() => { link_text = Some(String::new()); }
                NodeData::Element { .. } if block(tag) => newline(&mut output),
                _ => (),
            }
            traversal.push((node.clone(), Some(nonblank)));
            // Jsoup represents script/style contents as DataNode, not TextNode.
            if !matches!(tag, "script" | "style") {
                traversal.extend(node.children.borrow().iter().rev().cloned().map(|child|(child,None)));
            }
        } else if tag == "li" || tag == "br" { append(&mut output,"\n"); }
        else if block(tag) && entered != Some(nonblank) {
            if !output.is_empty() && !output.ends_with("\n\n") { newline(&mut output); append(&mut output,"\n"); }
        } else if tag == "a" {
            if let Some(href) = attribute(&node,"href") {
                let label = link_text.take().unwrap_or_default();
                // Plain preview only: show the authored URI rather than
                // rewriting it against the document base.
                if label != href && (absolute_link(&href) || base.as_ref().is_some_and(|url| {
                    url.join(&href).is_ok_and(|target| absolute_link(target.as_str()))
                })) {
                    append(&mut output, &format!(" <{href}>"));
                }
            }
        }
    }
    while output.ends_with('\n') { output.pop(); }
    output.replace(['\u{fffc}','\u{a0}'], " ")
}
fn name(node: &Handle) -> &str { match &node.data { NodeData::Element {name,..} => name.local.as_ref(), _ => "" } }
fn attribute(node: &Handle, key: &str) -> Option<String> { match &node.data {
    NodeData::Element { attrs,.. } => attrs.borrow().iter().find(|a|a.name.local.as_ref()==key).map(|a|a.value.to_string()), _ => None,
}}
fn normalized_text(text: &str) -> String {
    let mut out=String::new(); let mut space=false;
    for c in text.chars() {
        if matches!(c,' '| '\t' | '\n' | '\r' | '\x0c' | '\u{a0}') { if !space {out.push(' ');} space=true; }
        else if c != '\u{200b}' && c != '\u{ad}' {out.push(c);space=false;}
    } out
}
fn append(out:&mut String,text:&str) { if text != " " || !(out.is_empty() || out.ends_with([' ','\n'])) {out.push_str(text);} }
fn newline(out:&mut String) {if !out.is_empty() && !out.ends_with('\n') {out.push('\n');}}
fn block(tag:&str)->bool { matches!(tag,"html"|"head"|"body"|"frameset"|"script"|"noscript"|"style"|"meta"|"link"|"title"|"frame"|"noframes"|"section"|"nav"|"aside"|"hgroup"|"header"|"footer"|"p"|"h1"|"h2"|"h3"|"h4"|"h5"|"h6"|"ul"|"ol"|"pre"|"div"|"blockquote"|"hr"|"address"|"figure"|"figcaption"|"form"|"fieldset"|"ins"|"del"|"dl"|"dt"|"dd"|"li"|"table"|"caption"|"thead"|"tfoot"|"tbody"|"colgroup"|"col"|"tr"|"th"|"td"|"video"|"audio"|"canvas"|"details"|"menu"|"plaintext"|"template"|"article"|"main"|"svg"|"math"|"center"|"dir"|"applet"|"marquee"|"listing") }
fn absolute_link(href:&str)->bool {let Some((scheme,_))=href.split_once(':') else{return false;}; matches!(scheme.to_ascii_lowercase().as_str(),"http"|"https"|"ftp"|"file"|"jar"|"mailto")}

/// Outgoing signature policy. Not reader privacy filtering: remote image URLs
/// deliberately remain valid signature data, matching the existing policy.
pub fn sanitize_signature(html:&str)->String {
    if html.is_empty(){return String::new();}
    let tags:HashSet<&str>="a b blockquote br caption cite code col colgroup dd div dl dt em h1 h2 h3 h4 h5 h6 i img li ol p pre q small span strike strong sub sup table tbody td tfoot th thead tr u ul".split_whitespace().collect();
    let mut attributes:HashMap<&str,HashSet<&str>>=HashMap::new();
    for (tag,values) in [("a","href title"),("blockquote","cite"),("col","span width"),("colgroup","span width"),("img","align alt height src title width"),("ol","start type"),("q","cite"),("table","summary width"),("td","abbr axis colspan rowspan width"),("th","abbr axis colspan rowspan scope width"),("ul","type")] {
        attributes.insert(tag,values.split_whitespace().collect());
    }
    let cleaned = ammonia::Builder::empty().tags(tags).tag_attributes(attributes)
        .generic_attributes(["style","class","dir"].into_iter().collect())
        .clean_content_tags(["script","style"].into_iter().collect())
        .url_schemes(["http","https","ftp","mailto","tel","data","cid"].into_iter().collect())
        .url_relative(ammonia::UrlRelative::Deny).link_rel(None)
        .attribute_filter(|tag,attribute,value| {
            let allowed:&[&str]=match (tag,attribute) {
                ("a","href")=> &["ftp","http","https","mailto","tel"],
                ("img","src")=> &["http","https","data","cid"],
                ("blockquote"|"q","cite")=> &["http","https"],
                _=>return Some(Cow::Borrowed(value)),
            };
            let (scheme, rest) = value.split_once(':')?;
            let protocol = allowed.iter().find(|candidate| scheme.eq_ignore_ascii_case(candidate))?;
            if matches!(*protocol, "http" | "https" | "ftp") {
                let host = rest.strip_prefix("//")?;
                if host.starts_with(['/', '?', '#', '\\']) || !url::Url::parse(value).ok()?.has_host() {
                    return None;
                }
            }
            Some(Cow::Borrowed(value))
        }).clean(html).to_string();
    signature::format_clean(cleaned)
}
