//! Unicode decoding for incoming MIME display, not strict import admission.

use alloc::string::String;
use encoding_rs::{UTF_16BE, UTF_16LE};

/// The caller has resolved a UTF-16 MIME label. Only the generic label may
/// select byte order from an initial mark; without a mark it defaults to BE.
pub(super) fn utf16(bytes: &[u8], label: &str) -> String {
    let (codec, bytes) = if label.eq_ignore_ascii_case("utf-16le") {
        (UTF_16LE, bytes)
    } else if label.eq_ignore_ascii_case("utf-16") {
        if let Some(rest) = bytes.strip_prefix(b"\xff\xfe") {
            (UTF_16LE, rest)
        } else {
            (UTF_16BE, bytes.strip_prefix(b"\xfe\xff").unwrap_or(bytes))
        }
    } else {
        (UTF_16BE, bytes)
    };
    // Keep explicit-endian marks as decoded code points and replace malformed
    // input rather than rejecting the entire body or header word.
    codec.decode_without_bom_handling(bytes).0.into_owned()
}

/// The caller has resolved a UTF-32 MIME label. As with UTF-16, the generic
/// label can consume a mark. Explicit-endian decoding keeps a matching mark as
/// U+FEFF; platform UTF-32 codecs do not all agree on this behavior.
pub(super) fn utf32(bytes: &[u8], label: &str) -> String {
    let (little, bytes) = if label.eq_ignore_ascii_case("utf-32le") {
        (true, bytes)
    } else if label.eq_ignore_ascii_case("utf-32") {
        if let Some(rest) = bytes.strip_prefix(b"\xff\xfe\0\0") {
            (true, rest)
        } else {
            (false, bytes.strip_prefix(b"\0\0\xfe\xff").unwrap_or(bytes))
        }
    } else {
        (false, bytes)
    };
    let decode = if little { u32::from_le_bytes } else { u32::from_be_bytes };
    let (words, remainder) = bytes.as_chunks::<4>();
    let mut text = String::with_capacity(words.len());
    for &word in words {
        text.push(char::from_u32(decode(word)).unwrap_or(char::REPLACEMENT_CHARACTER));
    }
    if !remainder.is_empty() {
        text.push(char::REPLACEMENT_CHARACTER);
    }
    text
}
