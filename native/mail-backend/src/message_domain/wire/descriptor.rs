//! Structural interpretation follows Apache James mime4j's RawFieldParser and
//! FallbackBodyDescriptorBuilder (Apache License 2.0). This is intentionally
//! distinct from the stricter RFC 2231 decoding for displayed attachment names.
use alloc::{borrow::Cow, string::String, vec::Vec};
use core::str;

use super::{Descriptor, headers::Field};

fn wsp(b: u8) -> bool { matches!(b, b' ' | b'\t' | b'\r' | b'\n') }

fn java_trim(s: &str) -> &str { s.trim_matches(|c| c <= '\u{20}') }

fn unfolded(raw: &[u8]) -> Cow<'_, [u8]> {
    if raw.iter().any(|&b| matches!(b, b'\r' | b'\n')) {
        Cow::Owned(raw.iter().copied().filter(|&b| !matches!(b, b'\r' | b'\n')).collect())
    } else {
        Cow::Borrowed(raw)
    }
}

struct Cursor<'a> { rest: &'a [u8] }

impl Cursor<'_> {
    fn peek(&self) -> Option<u8> { self.rest.first().copied() }

    fn take(&mut self) -> Option<u8> {
        let (&b, tail) = self.rest.split_first()?;
        self.rest = tail;
        Some(b)
    }

    fn comment(&mut self) {
        self.take();
        let mut depth = 1usize;
        while let Some(b) = self.take() {
            match b {
                b'\\' => { self.take(); }
                b'(' => depth += 1,
                b')' => {
                    depth -= 1;
                    if depth == 0 { break; }
                }
                _ => (),
            }
        }
    }

    fn quoted(&mut self, out: &mut Vec<u8>) {
        self.take();
        let mut bytes = Vec::new();
        while let Some(b) = self.take() {
            match b {
                b'"' => break,
                b'\\' => {
                    let Some(escaped) = self.take() else { break; };
                    if !matches!(escaped, b'"' | b'\\') { bytes.push(b'\\'); }
                    bytes.push(escaped);
                }
                b'\r' | b'\n' => (),
                _ => bytes.push(b),
            }
        }
        if bytes.starts_with(b"=?") {
            if let Ok(text) = str::from_utf8(&bytes) {
                let decoded = super::super::header_words::decode(text);
                out.extend_from_slice(decoded.as_bytes());
                return;
            }
        }
        out.extend(bytes);
    }

    // Only parameters' values recognize quotes. Comments and whitespace
    // are insignificant except for one separating space when present.
    fn item(&mut self, delims: &[u8], value: bool) -> Vec<u8> {
        let mut out = Vec::new();
        let mut space = false;
        while let Some(b) = self.peek() {
            if delims.contains(&b) { break; }
            if wsp(b) {
                self.take();
                space = true;
            } else if b == b'(' {
                self.comment();
            } else {
                if space && !out.is_empty() { out.push(b' '); }
                space = false;
                if value && b == b'"' {
                    self.quoted(&mut out);
                } else {
                    self.take();
                    out.push(b);
                }
            }
        }
        out
    }
}

struct Content {
    media_type: Option<String>,
    boundary: Option<String>,
    charset: Option<String>,
}

fn content_type(raw: &[u8]) -> Content {
    let mut c = Cursor { rest: raw };
    let main = c.item(b";", false);
    let mut boundary = None;
    let mut charset = None;
    if c.take().is_some() {
        while !c.rest.is_empty() {
            let name = c.item(b"=;", false);
            let value = if c.take() == Some(b'=') {
                let value = c.item(b";", true);
                c.take();
                Some(value)
            } else {
                None
            };
            if name.eq_ignore_ascii_case(b"boundary") {
                boundary = value.and_then(|value| String::from_utf8(value).ok());
            } else if name.eq_ignore_ascii_case(b"charset") {
                charset = value.and_then(|value| {
                    let text = str::from_utf8(&value).ok()?;
                    let text = java_trim(text);
                    (!text.is_empty()).then(|| String::from(text))
                });
            }
        }
    }
    let media_type = str::from_utf8(&main).ok().and_then(|main| {
        let (ty, sub) = main.split_once('/')?;
        let (ty, sub) = (java_trim(ty), java_trim(sub));
        if ty.is_empty() || sub.is_empty() { return None; }
        let mut media = ty.to_lowercase();
        media.push('/');
        media.push_str(&sub.to_lowercase());
        (!media.starts_with("multipart/") || boundary.is_some()).then_some(media)
    });
    Content { media_type, boundary, charset }
}

fn transfer_encoding(raw: &[u8]) -> Option<String> {
    let unfolded = unfolded(raw);
    let text = java_trim(str::from_utf8(&unfolded).ok()?);
    (!text.is_empty()).then(|| text.to_lowercase())
}

fn immediate_is(raw: &[u8], expected: &[u8]) -> bool {
    // The decrypted path uses the immediate header value, not descriptor media
    // normalization (notably, whitespace by the slash is not erased here).
    let unfolded = unfolded(raw);
    Cursor { rest: &unfolded }.item(b";", false).eq_ignore_ascii_case(expected)
}

pub(super) fn build(fields: &[Field], default_media: &str) -> Descriptor {
    let (mut media, mut encoding, mut boundary, mut charset) = (None, None, None, None);
    let (mut explicit_message, mut attachment) = (false, false);
    for field in fields {
        if field.name.eq_ignore_ascii_case("Content-Transfer-Encoding") {
            if encoding.is_none() { encoding = transfer_encoding(&field.body); }
        } else if field.name.eq_ignore_ascii_case("Content-Type") {
            if !explicit_message {
                explicit_message = immediate_is(&field.body, b"message/rfc822");
            }
            if media.is_none() {
                let parsed = content_type(&field.body);
                // The builder updates charset even if this candidate fails
                // media-type admission, allowing it to survive in the default
                // descriptor if there is no later Content-Type.
                charset = parsed.charset;
                media = parsed.media_type;
                if media.as_deref().is_some_and(|ty| ty.starts_with("multipart/")) {
                    boundary = parsed.boundary;
                }
            }
        } else if field.name.eq_ignore_ascii_case("Content-Disposition") && !attachment {
            attachment = immediate_is(&field.body, b"attachment");
        }
    }
    let media_type = media.unwrap_or_else(|| String::from(default_media));
    if charset.is_none() && media_type.starts_with("text/") {
        charset = Some(String::from("us-ascii"));
    }
    // Fields retain their raw bytes. Invalid UTF-8 in a structural value is
    // inadmissible rather than replacing bytes and inventing a new boundary,
    // MIME type or encoding. Unrelated invalid params do not affect admission.
    Descriptor {
        media_type,
        encoding: encoding.unwrap_or_else(|| String::from("7bit")),
        boundary,
        charset,
        attached: explicit_message && attachment,
    }
}
