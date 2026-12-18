//! Quotes retain the source UTF-16 verbatim. Only new display fields are
//! escaped and linked; the platform supplies localized labels and dates.
use super::{html_insertion, output, HtmlWrapper};
use crate::html_conversion::append_fragment;
use alloc::{string::String, vec::Vec};

pub struct Quote {
    pub text: Vec<u16>,
    pub header: usize,
    pub footer: usize,
}

const PREAMBLE: &str = "<!DOCTYPE html PUBLIC \"-//W3C//DTD HTML 4.0 Transitional//EN\">\r\n<html>";
const HEAD: &str = "<head><meta content=\"text/html; charset=utf-8\" http-equiv=\"Content-Type\"></head>";
const OPEN: &str = "<div class=\"gmail_quote\">";
const CLOSE: &str = "</blockquote></div>";

mod restore;
pub use restore::restore_header;

pub fn prefix(body: &[u16], attribution: &[u16], unicode_space: bool) -> Result<Quote, ()> {
    let mut heading = String::from(OPEN);
    append_fragment(&mut heading, &String::from_utf16_lossy(attribution), false, false);
    heading.push_str("<blockquote class=\"gmail_quote\" style=\"margin: 0pt 0pt 0pt 0.8ex; border-left: 1px solid rgb(204, 204, 204); padding-left: 1ex;\">\r\n");
    assemble(body, &heading, CLOSE, unicode_space)
}

/// In order: From, Date, To, Cc, Subject. Absent and present-but-empty
/// recipients and subjects have different historical output.
pub fn header(
    body: &[u16], fields: [(&[u16], Option<&[u16]>); 5], unicode_space: bool,
) -> Result<Quote, ()> {
    let mut heading = String::from("<div style='font-size:10.0pt;font-family:\"Tahoma\",\"sans-serif\";padding:3.0pt 0in 0in 0in'>\r\n<hr style='border:none;border-top:solid #E1E1E1 1.0pt'>\r\n");
    for (index, (label, value)) in fields.into_iter().enumerate() {
        let Some(value) = value else { continue };
        if index < 2 && value.is_empty() { continue; }
        heading.push_str("<b>");
        heading.push_str(&String::from_utf16_lossy(label));
        heading.push_str("</b> ");
        let value = String::from_utf16_lossy(value);
        if index == 1 {
            heading.push_str(&value);
        } else {
            append_fragment(&mut heading, &value, false, true);
        }
        heading.push_str("<br>\r\n");
    }
    heading.push_str("</div>\r\n<br>\r\n");
    assemble(body, &heading, "", unicode_space)
}

fn assemble(body: &[u16], heading: &str, close: &str, unicode_space: bool) -> Result<Quote, ()> {
    let (wrapper, start, end) = html_insertion(body, unicode_space);
    let (before, head, tail) = match wrapper {
        HtmlWrapper::None => ("", "", ""),
        HtmlWrapper::AddHead => ("", HEAD, ""),
        HtmlWrapper::Fragment => (PREAMBLE, HEAD, "</html>"),
    };
    // All generated wrappers except the localized heading are ASCII.
    let heading_len = heading.encode_utf16().count();
    let size = [before.len(), head.len(), tail.len(), heading_len, close.len()]
        .into_iter().fold(body.len(), usize::saturating_add);
    let mut text = output(size)?;
    text.extend_from_slice(&body[..start]);
    text.extend(before.encode_utf16());
    text.extend(head.encode_utf16());
    let header = text.len();
    text.extend(heading.encode_utf16());
    let mut footer = end + heading_len;
    if start <= end {
        footer += head.len() + before.len();
        text.extend_from_slice(&body[start..end]);
        text.extend(close.encode_utf16());
        text.extend_from_slice(&body[end..]);
    } else {
        // Malformed input can have a closing body before the opening tag.
        // Preserve the old insertion semantics instead of reversing anchors.
        text.extend_from_slice(&body[start..]);
        text.splice(footer..footer, close.bytes().map(u16::from));
    }
    text.extend(tail.encode_utf16());
    Ok(Quote { text, header, footer: footer + close.len() })
}

#[cfg(test)]
mod tests {
    use super::*;
    fn units(text: &str) -> Vec<u16> { text.encode_utf16().collect() }

    #[test]
    fn insertion_preserves_original_units_and_footer() {
        let body = [0xd800, 0, 38, 90];
        let result = prefix(&body, &units("✉ <me>"), false).unwrap();
        assert!(result.text[..result.header].ends_with(&units(HEAD)));
        assert!(result.text[result.header..].starts_with(&units("<div class=\"gmail_quote\"><div dir=\"auto\">✉ &lt;me&gt;</div>")));
        let footer = units("</blockquote></div>");
        assert!(result.text[..result.footer].ends_with(&footer));
        assert!(result.text[..result.footer - footer.len()].ends_with(&body));
        assert_eq!(result.text[result.footer..], units("</html>"));
    }

    #[test]
    fn forwarded_html_keeps_label_for_empty_subject() {
        let mut fields: [(&[u16], Option<&[u16]>); 5] = [(&[], None); 5];
        let subject = units("Subject:");
        fields[4] = (&subject, Some(&[]));
        let result = header(&units("<html>📦</html>"), fields, false).unwrap();
        assert_eq!(result.header, 6 + HEAD.len());
        assert!(String::from_utf16_lossy(&result.text).contains("<b>Subject:</b> <span dir=\"auto\"></span>"));
        assert_eq!(result.text[result.footer..], units("</html>"));
    }
}
