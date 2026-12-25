//! Assembly accepts shared conversion and reader sanitization implementations.
//! Authored HTML remains untrusted until `sanitize` returns successfully.
use alloc::{string::String, vec::Vec};
use super::{Extraction, PartRef, Viewable};

pub trait DisplayText {
    type Error;
    fn decode(&mut self, part: &PartRef) -> Result<Option<String>, Self::Error>;
    fn filename(&mut self, part: &PartRef) -> Result<String, Self::Error>;
    fn text_to_html(&mut self, text: &str) -> String;
    fn html_to_text(&mut self, html: &str) -> String;
    fn sanitize(&mut self, html: &str, generated: bool) -> Result<String, Self::Error>;
    fn header_label(&mut self, name: &str) -> String;
    fn no_subject(&mut self) -> String;
    fn header_value(&mut self, _name: &str, value: &str) -> String { String::from(value) }
}
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum EmptyBodyEvidence {
    #[default]
    Unknown,
    EmptyPlain,
    EmptyHtml,
    RemoteImagesOnly,
    VisiblePlainText,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DisplayContent {
    pub html: String,
    pub text: Option<String>,
    /// App-generated HTML fragment for the plain representation.
    pub formatted_plain: Option<String>,
    pub has_original_plain: bool,
    pub missing_parts: Vec<PartRef>,
    pub empty_body_evidence: EmptyBodyEvidence,
    pub generated: bool,
}

pub fn assemble<C: DisplayText>(extraction: &Extraction, plain: bool, converter: &mut C) -> Result<DisplayContent, C::Error> {
    let views = extraction.viewables.as_slice();
    let mut missing_parts = Vec::new();
    let generated = generated_html(views);
    let mut empty_body_evidence = EmptyBodyEvidence::Unknown;
    let (source, text, mut formatted_plain, has_original_plain) = match views {
        [view @ (Viewable::Plain(part) | Viewable::Html(part))] => {
            let is_plain = matches!(view, Viewable::Plain(_));
            match converter.decode(part)? {
                Some(decoded) => {
                    empty_body_evidence = classify_body(&decoded, is_plain, !extraction.attachments.is_empty());
                    if is_plain {
                        let source = converter.text_to_html(&decoded);
                        let fragment = source.clone();
                        (source, plain.then_some(decoded), Some(fragment), true)
                    } else {
                        let text = plain.then(|| converter.html_to_text(&decoded));
                        (decoded, text, None, false)
                    }
                }
                None => {
                    missing_parts.push(part.clone());
                    (String::new(), plain.then(String::new), None, false)
                }
            }
        }
        _ => {
            let mut html = String::new();
            render(&mut html, views, true, false, false, converter, &mut missing_parts)?;
            let text = if plain {
                let mut text = String::new();
                render(&mut text, views, false, false, false, converter, &mut missing_parts)?;
                Some(text)
            } else {
                None
            };
            let original = plain && matches!(views, [Viewable::Alternative { plain, .. }] if !plain.is_empty());
            (html, text, None, original)
        }
    };
    if formatted_plain.is_none() {
        formatted_plain = text.as_deref().map(|text| converter.text_to_html(text));
    }
    let html = converter.sanitize(&source, generated)?;
    Ok(DisplayContent { html, text, formatted_plain, has_original_plain, missing_parts, empty_body_evidence, generated })
}

fn selected<'a>(plain: &'a [Viewable], authored: &'a [Viewable], html: bool) -> &'a [Viewable] {
    let (preferred, fallback) = if html { (authored, plain) } else { (plain, authored) };
    if preferred.is_empty() { fallback } else { preferred }
}

/// Trust is derived from the selected MIME shape, including undecodable authored
/// parts. The plain projection never changes the HTML document's trust level.
fn generated_html(views: &[Viewable]) -> bool {
    let mut has_plain = false;
    for view in views {
        match view {
            Viewable::Plain(_) => has_plain = true,
            Viewable::MessageHeader { .. } => {}
            Viewable::Alternative { plain, html } if generated_html(selected(plain, html, true)) => {
                has_plain = true;
            }
            _ => return false,
        }
    }
    has_plain
}

fn render<C: DisplayText>(
    out: &mut String, views: &[Viewable], html: bool, mut divider: bool, in_alternative: bool,
    c: &mut C, missing: &mut Vec<PartRef>,
) -> Result<(), C::Error> {
    for view in views {
        match view {
            Viewable::Plain(part) | Viewable::Html(part) => {
                if divider { add_divider(out, &c.filename(part)?, html); }
                if let Some(decoded) = c.decode(part)? {
                    match (html, matches!(view, Viewable::Html(_))) {
                        (true, false) => out.push_str(&c.text_to_html(&decoded)),
                        (false, true) => out.push_str(&c.html_to_text(&decoded)),
                        _ => out.push_str(&decoded),
                    }
                } else if !missing.contains(part) {
                    missing.push(part.clone());
                }
                divider = true;
            }
            Viewable::Alternative { plain, html: authored } => {
                // The first selected child owns the incoming divider and filename.
                render(out, selected(plain, authored, html), html, divider, true, c, missing)?;
                divider = true;
            }
            Viewable::MessageHeader { part, headers } if !in_alternative => {
                if divider { add_divider(out, &c.filename(part)?, html); }
                add_message_header(out, headers, html, c);
                divider = false;
            }
            // The alternative projection does not emit encapsulated headers.
            Viewable::MessageHeader { .. } => divider = true,
        }
    }
    Ok(())
}

fn add_message_header<C: DisplayText>(out: &mut String, headers: &[(String, String)], html: bool, c: &mut C) {
    let first = |name: &str| headers.iter().find(|(key, _)| key.eq_ignore_ascii_case(name)).map(|(_, value)| value.as_str());
    let rows = ["From", "To", "Cc", "Date", "Subject"].into_iter().filter_map(|name| {
        let raw = if name == "From" {
            first(name).filter(|value| !value.is_empty()).or_else(|| first("Sender"))
        } else {
            first(name)
        };
        let value = match raw {
            Some(value) => c.header_value(name, value),
            None if name == "Subject" => c.no_subject(),
            None => return None,
        };
        if name != "Subject" && value.trim().is_empty() { return None; }
        Some((c.header_label(name), value))
    });
    add_message_rows(out, rows, html);
}

/// Append already localized, selected header pairs. A blank subject still
/// occupies its row, and neither labels nor values are trusted HTML.
pub fn add_message_rows<L: AsRef<str>, V: AsRef<str>>(
    out: &mut String, rows: impl IntoIterator<Item = (L, V)>, html: bool,
) {
    if html { out.push_str("<table style=\"border: 0\">"); }
    for (label, value) in rows {
        if html {
            out.push_str("<tr><th style=\"text-align: left; vertical-align: top;\">");
            escape(out, label.as_ref());
            out.push_str("</th><td>");
            escape(out, value.as_ref());
            out.push_str("</td></tr>");
        } else {
            out.push_str(label.as_ref());
            out.push(' ');
            out.push_str(value.as_ref());
            out.push_str("\r\n");
        }
    }
    out.push_str(if html { "</table>" } else { "\r\n" });
}

fn ascii_body_space(ch: char) -> bool { matches!(ch, ' ' | '\t' | '\r' | '\n' | '\x0c') }

pub fn classify_body(decoded: &str, plain: bool, has_files: bool) -> EmptyBodyEvidence {
    use EmptyBodyEvidence::*;
    if !has_files {
        return if plain && decoded.chars().next().is_some_and(char::is_alphanumeric) {
            VisiblePlainText
        } else {
            Unknown
        };
    }
    if decoded.encode_utf16().take(8193).count() > 8192 { return Unknown; }
    if decoded.chars().all(ascii_body_space) {
        return if plain { EmptyPlain } else { EmptyHtml };
    }
    if plain || !decoded.trim_start().starts_with('<') { return Unknown; }
    #[cfg(feature = "html-conversion")]
    { classify_html(decoded) }
    #[cfg(not(feature = "html-conversion"))]
    { Unknown }
}

#[cfg(feature = "html-conversion")]
fn classify_html(decoded: &str) -> EmptyBodyEvidence {
    use html5ever::{parse_document, tendril::TendrilSink};
    use markup5ever_rcdom::{NodeData, RcDom};
    use EmptyBodyEvidence::*;

    let document = parse_document(RcDom::default(), Default::default()).one(decoded);
    let mut pending = alloc::vec![document.document.clone()];
    let mut images = false;
    while let Some(node) = pending.pop() {
        match &node.data {
            NodeData::Document | NodeData::Comment { .. } | NodeData::Doctype { .. } => {}
            NodeData::Text { contents } if contents.borrow().chars().all(ascii_body_space) => {}
            NodeData::Element { name, attrs, .. } => {
                let attrs = attrs.borrow();
                match name.local.as_ref() {
                    "html" | "head" | "body" | "div" | "span" | "p" if attrs.is_empty() => {}
                    "img" => {
                        let mut remote = false;
                        for attr in attrs.iter() {
                            match attr.name.local.as_ref() {
                                "src" => {
                                    let src = attr.value.as_bytes();
                                    remote = [&b"http://"[..], &b"https://"[..]].into_iter().any(|prefix|
                                        src.get(..prefix.len()).is_some_and(|s| s.eq_ignore_ascii_case(prefix))
                                    );
                                }
                                "alt" if attr.value.is_empty() => {}
                                _ => return Unknown,
                            }
                        }
                        if !remote { return Unknown; }
                        images = true;
                    }
                    _ => return Unknown,
                }
            }
            _ => return Unknown,
        }
        pending.extend(node.children.borrow().iter().cloned());
    }
    if images { RemoteImagesOnly } else { EmptyHtml }
}

fn escape(out: &mut String, value: &str) { for ch in value.chars() { match ch { '&' => out.push_str("&amp;"), '<' => out.push_str("&lt;"), '>' => out.push_str("&gt;"), '"' => out.push_str("&quot;"), '\'' => out.push_str("&#39;"), _ => out.push(ch) } } }
pub fn add_divider(out: &mut String, filename: &str, html: bool) {
    if html { out.push_str("<p style=\"margin-top: 2.5em; margin-bottom: 1em; border-bottom: 1px solid #000\">"); escape(out, filename); out.push_str("</p>"); }
    else {
        out.push_str("\r\n\r\n");
        let mut name = String::new(); let mut units = 0;
        if filename.encode_utf16().count() > 65 { for ch in filename.chars() { if units + ch.len_utf16() > 62 { break; } name.push(ch); units += ch.len_utf16(); } name.push_str("..."); }
        else { name.push_str(filename); }
        let used = if name.is_empty() { 0 } else { out.push_str("----- "); out.push_str(&name); out.push(' '); 7 + name.encode_utf16().count() };
        for _ in used..72 { out.push('-'); } out.push_str("\r\n\r\n");
    }
}

#[cfg(test)]
mod framing_tests {
    use super::*;

    #[test]
    fn localized_header_and_divider_escape_untrusted_text_and_keep_blank_subject() {
        let fields = [("From <", "O'Reilly & \"Co\""), ("Subject:", "")];
        let mut html = String::new();
        add_divider(&mut html, "<img>", true);
        add_message_rows(&mut html, fields, true);
        assert!(html.contains("&lt;img&gt;</p><table"));
        assert!(html.contains("From &lt;</th><td>O&#39;Reilly &amp; &quot;Co&quot;"));
        assert!(html.ends_with("Subject:</th><td></td></tr></table>"));
        let mut plain = String::new();
        add_message_rows(&mut plain, fields, false);
        assert_eq!(plain, "From < O'Reilly & \"Co\"\r\nSubject: \r\n\r\n");
    }
}
