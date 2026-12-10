//! RFC 2047 display decoding. Wire values remain the caller's source of truth.

use alloc::{string::String, vec::Vec};
use core::str;

use super::transfer;

/// Decode an unstructured display value or an already parsed display phrase.
/// Do not decode a complete address field before parsing its address syntax.
pub fn decode(value: &str) -> String {
    #[cfg(feature = "charset")]
    { decode_with(value, |label, bytes| super::charset::decode_supported_word(bytes, label, None)) }
    #[cfg(not(feature = "charset"))]
    { decode_with(value, |_, _| None) }
}

#[cfg(feature = "charset")]
pub fn decode_for_message(value: &str, message: &super::Headers) -> String {
    decode_with(value, |label, bytes| super::charset::decode_supported_word(bytes, label, Some(message)))
}

/// Like [decode], with an optional converter for charsets other than UTF-8,
/// US-ASCII, and ISO-8859-1. Invalid and unsupported runs retain their wire
/// spelling, including whitespace adjacent to those runs.
pub fn decode_with(
    value: &str,
    mut charset: impl FnMut(&str, &[u8]) -> Option<String>,
) -> String {
    let mut out = String::with_capacity(value.len());
    let mut rest = value;
    let mut previous_decoded = false;
    while let Some(start) = rest.find("=?") {
        let separator = &rest[..start];
        let raw = &rest[start..];
        let Some(word) = Word::parse(raw) else {
            out.push_str(&rest[..start + 2]);
            rest = &raw[2..];
            previous_decoded = false;
            continue;
        };
        let mut end = word.end;
        if let Some(mut bytes) = word.bytes() {
            // Decode adjacent compatible words together so a multibyte
            // character or stateful charset sequence may cross a word boundary.
            loop {
                let next = raw[end..].trim_start_matches(folding_space);
                let Some(other) = Word::parse(next) else { break };
                if word.encoding != other.encoding || !word.charset.eq_ignore_ascii_case(other.charset) {
                    break;
                }
                let Some(next_bytes) = other.bytes() else { break };
                bytes.extend_from_slice(&next_bytes);
                end = raw.len() - next.len() + other.end;
            }
            if let Some(decoded) = decode_charset(word.charset, &bytes, &mut charset) {
                if !previous_decoded || !separator.chars().all(folding_space) {
                    out.push_str(separator);
                }
                out.push_str(&decoded);
                rest = &raw[end..];
                previous_decoded = true;
                continue;
            }
        }
        out.push_str(separator);
        out.push_str(&raw[..end]);
        rest = &raw[end..];
        previous_decoded = false;
    }
    out.push_str(rest);
    out
}

fn folding_space(c: char) -> bool {
    matches!(c, ' ' | '\t' | '\r' | '\n')
}

fn decode_charset(
    name: &str,
    bytes: &[u8],
    charset: &mut impl FnMut(&str, &[u8]) -> Option<String>,
) -> Option<String> {
    if name.eq_ignore_ascii_case("utf-8") || name.eq_ignore_ascii_case("utf8") {
        str::from_utf8(bytes).ok().map(String::from)
    } else if name.eq_ignore_ascii_case("us-ascii") || name.eq_ignore_ascii_case("ascii") {
        bytes.is_ascii().then(|| bytes.iter().copied().map(char::from).collect())
    } else if name.eq_ignore_ascii_case("iso-8859-1")
        || name.eq_ignore_ascii_case("latin1")
        || name.eq_ignore_ascii_case("latin-1")
    {
        Some(bytes.iter().copied().map(char::from).collect())
    } else {
        charset(name, bytes)
    }
}

struct Word<'a> {
    charset: &'a str,
    encoding: u8,
    text: &'a [u8],
    end: usize,
}

impl<'a> Word<'a> {
    fn parse(raw: &'a str) -> Option<Self> {
        let body = raw.strip_prefix("=?")?;
        let charset_end = body.bytes().position(|b| {
            !b.is_ascii_graphic() || b"()<>@,;:\\\"/[]?=".contains(&b)
        })?;
        let name = &body[..charset_end];
        // RFC 2231 permits a language suffix; it does not affect decoding.
        let charset = name.split('*').next()?;
        if charset.is_empty() || body.as_bytes()[charset_end] != b'?' {
            return None;
        }
        let [encoding, b'?', text @ ..] = &body.as_bytes()[charset_end + 1..] else { return None };
        let text_end = text.iter().position(|&b| !b.is_ascii_graphic() || b == b'?')?;
        if text_end == 0 || !text[text_end..].starts_with(b"?=") {
            return None;
        }
        Some(Self {
            charset,
            encoding: encoding.to_ascii_lowercase(),
            text: &text[..text_end],
            end: charset_end + text_end + 7,
        })
    }

    fn bytes(&self) -> Option<Vec<u8>> {
        match self.encoding {
            b'b' => transfer::decode(self.text, "base64", self.text.len()).ok(),
            b'q' => quoted_word(self.text),
            _ => None,
        }
    }
}

fn quoted_word(text: &[u8]) -> Option<Vec<u8>> {
    let mut bytes = Vec::with_capacity(text.len());
    let mut text = text.iter().copied();
    while let Some(byte) = text.next() {
        bytes.push(match byte {
            b'_' => b' ',
            b'=' => (hex(text.next()?)? << 4) | hex(text.next()?)?,
            _ => byte,
        });
    }
    Some(bytes)
}

fn hex(byte: u8) -> Option<u8> {
    Some(match byte {
        b'0'..=b'9' => byte - b'0',
        b'a'..=b'f' => byte - b'a' + 10,
        b'A'..=b'F' => byte - b'A' + 10,
        _ => return None,
    })
}
