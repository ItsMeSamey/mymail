//! Concrete reader conversion. CSS and remote image URLs remain sender content;
//! callers MUST render with the existing isolated reader network/image policy.
extern crate std;
use alloc::{string::String, vec::Vec};
use super::{assembly::DisplayText, with_part_context, PartRef};
use crate::message_domain::{Entity, Headers};

pub type CharsetCodec = fn(&str, &[u8]) -> Option<String>;
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Error { MissingPart, Transfer, UnknownCharset }
pub struct ReaderText<'a, 'wire> {
    pub root: &'a Entity<'wire>,
    /// Enclosing headers of this selected source, not the replaced outer
    /// message. Encapsulated messages take over the context as paths descend.
    pub enclosing_message: Option<&'a Headers>,
    /// Explicit absence in a partial projection, distinct from decoded zero bytes.
    pub unavailable_parts: &'a [Vec<usize>],
    /// Optional carrier/platform codec tried before the shared native fallback.
    pub charset_codec: Option<CharsetCodec>,
    /// Already decoded names from the attachment metadata owner, keyed by source path.
    pub filenames: &'a [(Vec<usize>, String)],
    pub labels: &'a [(&'a str, &'a str)],
    pub no_subject_label: &'a str,
    pub format_header: fn(&str, &str) -> String,
    pub generated_prefix: Option<&'a str>,
    pub display_head: &'a str,
    pub display_classes: &'a [&'a str],
}
impl DisplayText for ReaderText<'_, '_> {
    type Error = Error;
    fn decode(&mut self, part: &PartRef) -> Result<Option<String>, Error> {
        if self.unavailable_parts.iter().any(|path| path == &part.path) {
            return Ok(None);
        }
        let codec = self.charset_codec;
        Ok(with_part_context(self.root, self.enclosing_message, &part.path, |entity, enclosing| {
            if entity.media_type != part.media_type || entity.fields.content_id != part.content_id {
                return None;
            }
            let bytes = entity.decode_body(crate::mime_structure::MAX_COMPLETE).ok()?;
            let media = entity.fields.media.as_deref();
            let content = media.and_then(crate::mime_structure::framing::content_type);
            let charset = content.as_ref().and_then(|c| c.charset.as_deref());
            let sniffed = if charset.is_none() && entity.media_type == "text/html" {
                sniff_html_charset(&bytes)
            } else { None };
            let mut text = crate::message_domain::charset::decode_message_with(
                &bytes, charset.or(sniffed.as_deref()), enclosing,
                |label, bytes| codec.and_then(|decode| decode(label, bytes)),
            ).ok()?;
            if let Some(delete_space) = media.and_then(crate::mime_structure::framing::reader_plain_flowed) {
                text = crate::flowed::deflow(&text, delete_space);
            }
            Some(clearsigned(text))
        }).flatten())
    }

    fn filename(&mut self, part: &PartRef) -> Result<String, Error> {
        Ok(self.filenames.iter().find(|(path, _)| path == &part.path).map(|(_, name)| name.clone()).unwrap_or_default())
    }
    fn text_to_html(&mut self, text: &str) -> String { crate::html_conversion::text_to_html_fragment(text) }
    fn html_to_text(&mut self, html: &str) -> String { crate::html_conversion::html_to_text(html) }
    fn sanitize(&mut self, html: &str, generated: bool) -> Result<String, Error> { Ok(super::cleaner::clean_for_display(html, generated, self.generated_prefix, self.display_head, self.display_classes)) }
    fn header_label(&mut self, name: &str) -> String { String::from(self.labels.iter().find(|(key, _)| key.eq_ignore_ascii_case(name)).map(|(_, label)| *label).unwrap_or(name)) }
    fn header_value(&mut self, name: &str, value: &str) -> String { (self.format_header)(name, value) }
    fn no_subject(&mut self) -> String { String::from(self.no_subject_label) }
}
/// Structural cleaner for the isolated reader, not a standalone browser security
/// boundary: retained style declarations require the reader's network interceptor.
pub fn sanitize_reader(html: &str) -> String { super::cleaner::clean(html) }

// Matches the retained OpenPgpUtils display extraction; no verification or
// cryptographic authority is inferred from these sender-controlled markers.
fn clearsigned(text: String) -> String {
    if !text.starts_with("-----BEGIN PGP SIGNED MESSAGE-----") { return text; }
    let start = text.find("\r\n\r\n").map_or(3, |i| i + 4);
    let end = text.find("-----BEGIN PGP SIGNATURE-----").unwrap_or(text.len());
    text.get(start..end).map(String::from).unwrap_or(text)
}

fn sniff_html_charset(bytes: &[u8]) -> Option<String> {
    static PATTERN: std::sync::OnceLock<Option<regex::Regex>> = std::sync::OnceLock::new();
    let regex = PATTERN.get_or_init(|| {
        regex::Regex::new(r#"(?i)<meta http-equiv="?Content-Type"? content="text/html; charset=(.+?)">"#).ok()
    }).as_ref()?;
    let prefix: String = bytes.iter().take(256)
        .map(|&b| if b.is_ascii() { char::from(b) } else { '\u{fffd}' }).collect();
    regex.captures(&prefix).and_then(|c| c.get(1)).map(|m| String::from(m.as_str()))
}
