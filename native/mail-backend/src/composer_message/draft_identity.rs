//! Existing X-K9mail-Identity draft wire format. Offsets and lengths count UTF-16
//! code units, not UTF-8 bytes. No persistence or message-reference resolution.
use alloc::{string::{String, ToString}, vec::Vec};

pub const HEADER_NAME: &str = "X-K9mail-Identity";
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum IdentityField {
    Length, Offset, FooterOffset, PlainLength, PlainOffset, MessageFormat,
    MessageReadReceipt, Signature, SignatureIsHtml, Name, Email, OriginalMessage,
    CursorPosition, QuotedTextMode, QuoteStyle,
}
impl IdentityField {
    pub fn key(self) -> &'static str {
        match self {
            Self::Length => "l", Self::Offset => "o", Self::FooterOffset => "fo",
            Self::PlainLength => "pl", Self::PlainOffset => "po", Self::MessageFormat => "f",
            Self::MessageReadReceipt => "r", Self::Signature => "s", Self::SignatureIsHtml => "sh",
            Self::Name => "n", Self::Email => "e", Self::OriginalMessage => "m",
            Self::CursorPosition => "p", Self::QuotedTextMode => "q", Self::QuoteStyle => "qs",
        }
    }
}
/// Stable ABI order shared with Android IdentityField.values().
pub const FIELDS: [IdentityField; 15] = [IdentityField::Length, IdentityField::Offset,
    IdentityField::FooterOffset, IdentityField::PlainLength, IdentityField::PlainOffset,
    IdentityField::MessageFormat, IdentityField::MessageReadReceipt, IdentityField::Signature,
    IdentityField::SignatureIsHtml, IdentityField::Name, IdentityField::Email,
    IdentityField::OriginalMessage, IdentityField::CursorPosition, IdentityField::QuotedTextMode,
    IdentityField::QuoteStyle];

#[derive(Clone, Default)]
pub struct IdentityHeader { fields: Vec<(IdentityField, String)> }
impl IdentityHeader {
    pub fn get(&self, key: IdentityField) -> Option<&str> {
        self.fields.iter().find(|(field, _)| *field == key).map(|(_, value)| value.as_str())
    }
    pub fn integer(&self, key: IdentityField) -> Option<i32> { self.get(key)?.parse().ok() }
    pub fn fields(&self) -> &[(IdentityField, String)] { &self.fields }
}

/// Composed regions are an all-or-nothing pair, matching TextBody metadata.
#[derive(Clone, Copy)]
pub struct ComposedSpan { pub length: i32, pub offset: i32 }
pub struct BuildIdentityHeader<'a> {
    pub body_text: &'a str,
    pub body_span: Option<ComposedSpan>,
    /// Some(None) means a plain alternative exists but has no composed span.
    pub plain_body: Option<Option<ComposedSpan>>,
    pub footer_offset: Option<i32>,
    pub quote_style: &'a str,
    pub message_format: &'a str,
    pub signature_use: bool,
    pub signature_changed: bool,
    pub signature: Option<&'a str>,
    pub signature_is_html: bool,
    pub identity_changed: bool,
    pub name: Option<&'a str>,
    pub email: Option<&'a str>,
    pub original_message: Option<&'a str>,
    pub cursor_position: i32,
    pub quoted_text_mode: &'a str,
}

pub fn build(input: &BuildIdentityHeader<'_>) -> String {
    let mut query = String::from("!");
    let length = input.body_text.encode_utf16().count();
    match input.body_span {
        Some(span) => { append(&mut query, "l", &span.length.to_string()); append(&mut query, "o", &span.offset.to_string()); }
        None => { append(&mut query, "l", &length.to_string()); append(&mut query, "o", "0"); }
    }
    if let Some(offset) = input.footer_offset { append(&mut query, "fo", &offset.to_string()); }
    if let Some(plain) = input.plain_body {
        match plain {
            Some(span) => { append(&mut query, "pl", &span.length.to_string()); append(&mut query, "po", &span.offset.to_string()); }
            // Legacy builder intentionally falls back to primary-body length.
            None => { append(&mut query, "pl", &length.to_string()); append(&mut query, "po", "0"); }
        }
    }
    append(&mut query, "qs", input.quote_style);
    append(&mut query, "f", input.message_format);
    if input.signature_use && input.signature_changed {
        append(&mut query, "s", input.signature.unwrap_or("null"));
        append(&mut query, "sh", if input.signature_is_html { "true" } else { "false" });
    }
    if input.identity_changed {
        append(&mut query, "n", input.name.unwrap_or_default());
        append(&mut query, "e", input.email.unwrap_or("null"));
    }
    if let Some(reference) = input.original_message { append(&mut query, "m", reference); }
    append(&mut query, "p", &input.cursor_position.to_string());
    append(&mut query, "q", input.quoted_text_mode);
    let (first, rest) = lines(query.as_bytes());
    if rest.len() == 0 { return query; }
    let mut folded = String::with_capacity(query.len() + 3 * rest.len());
    folded.push_str(&query[..first.len()]);
    for chunk in rest {
        folded.push_str("\r\n ");
        // Query encoding emits ASCII only.
        folded.push_str(core::str::from_utf8(chunk).unwrap_or_default());
    }
    folded
}

/// The encoded query is ASCII. Accept either native bytes or Android
/// UTF-16 units without decoding or re-encoding a percent escape.
pub fn lines<T>(query: &[T]) -> (&[T], core::slice::Chunks<'_, T>) {
    let first = 72 - HEADER_NAME.len() - 2;
    let (head, tail) = query.split_at(query.len().min(first));
    (head, tail.chunks(71))
}

fn append(query: &mut String, key: &str, value: &str) {
    if query.len() > 1 { query.push('&'); }
    query.push_str(key); query.push('=');
    const HEX: &[u8] = b"0123456789ABCDEF";
    for byte in value.bytes() {
        if byte.is_ascii_alphanumeric() || b"_-!.~'()*".contains(&byte) { query.push(byte as char); }
        else { query.push('%'); query.push(HEX[(byte >> 4) as usize] as char); query.push(HEX[(byte & 15) as usize] as char); }
    }
}

pub fn parse(value: &str) -> IdentityHeader {
    let unfolded = unfold(value);
    let mut header = IdentityHeader::default();
    if unfolded.starts_with('!') && unfolded.len() > 2 {
        for part in unfolded[1..].split('&') {
            let (key, value) = part.split_once('=').unwrap_or((part, ""));
            if let Some(field) = FIELDS.iter().find(|field| field.key() == key) {
                if header.get(*field).is_none() { header.fields.push((*field, decode_query(value))); }
            }
        }
        // The JVM parser only logs invalid integers; retaining their raw value
        // is required. Consumers use integer() to avoid throwing on bad input.
    } else {
        let mut tokens = unfolded.split(':').filter(|token| !token.is_empty());
        if let Some(value) = tokens.next() {
            if let Ok(length) = decode_legacy(value).parse::<i32>() {
                header.fields.push((IdentityField::Length, length.to_string()));
            }
        }
        for field in [IdentityField::Signature, IdentityField::Name, IdentityField::Email, IdentityField::QuotedTextMode] {
            if let Some(value) = tokens.next() { header.fields.push((field, decode_legacy(value))); }
        }
    }
    header
}

fn decode_query(value: &str) -> String {
    if !value.contains(['+', '%']) { return String::from(value); }
    let bytes = value.as_bytes(); let mut out = Vec::with_capacity(bytes.len()); let mut at = 0;
    while at < bytes.len() {
        match bytes[at] {
            b'+' => { out.push(b' '); at += 1; }
            b'%' => {
                if let (Some(a), Some(b)) = (bytes.get(at + 1).and_then(|b| hex(*b)), bytes.get(at + 2).and_then(|b| hex(*b))) {
                    out.push((a << 4) | b); at += 3;
                } else { out.extend_from_slice("\u{fffd}".as_bytes()); at = (at + 3).min(bytes.len()); }
            }
            byte => { out.push(byte); at += 1; }
        }
    }
    decoded(out)
}

fn decoded(bytes: Vec<u8>) -> String {
    String::from_utf8(bytes).unwrap_or_else(|bad| String::from_utf8_lossy(bad.as_bytes()).into_owned())
}
fn hex(byte: u8) -> Option<u8> {
    match byte { b'0'..=b'9' => Some(byte - b'0'), b'a'..=b'f' => Some(byte - b'a' + 10), b'A'..=b'F' => Some(byte - b'A' + 10), _ => None }
}

// Compatibility decoder ignores nonalphabet bytes, stops at padding, and only
// flushes partial groups at padding (not EOF), as the legacy Apache codec did.
fn decode_legacy(value: &str) -> String {
    let mut out = Vec::new(); let mut bits = 0u32; let mut count = 0;
    for byte in value.bytes() {
        if byte == b'=' {
            if count == 2 { out.push((bits >> 4) as u8); }
            else if count == 3 { out.push((bits >> 10) as u8); out.push((bits >> 2) as u8); }
            break;
        }
        let digit = match byte { b'A'..=b'Z' => byte - b'A', b'a'..=b'z' => byte - b'a' + 26,
            b'0'..=b'9' => byte - b'0' + 52, b'+' => 62, b'/' => 63, _ => continue };
        bits = (bits << 6) | u32::from(digit); count += 1;
        if count == 4 { out.push((bits >> 16) as u8); out.push((bits >> 8) as u8); out.push(bits as u8); bits = 0; count = 0; }
    }
    decoded(out)
}

fn unfold(value: &str) -> alloc::borrow::Cow<'_, str> {
    use alloc::borrow::Cow;
    if !value.contains("\n ") { return Cow::Borrowed(value); }
    let mut result = String::with_capacity(value.len());
    let mut remaining = value;
    while let Some((part, rest)) = remaining.split_once("\n ") {
        result.push_str(part.strip_suffix('\r').unwrap_or(part));
        remaining = rest;
    }
    result.push_str(remaining);
    Cow::Owned(result)
}
