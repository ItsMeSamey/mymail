//! Conservative inline display projection; the source retains the full MIME message.
use crate::body_decode::{base64, quoted_printable, Base64Padding, QuotedMode};
use crate::flowed;
use std::borrow::Cow;

const MAX_HEADERS: usize = 64 * 1024;
const MAX_TEXT: usize = 1024 * 1024;
const MAX_FROM: usize = 4096;
pub(super) struct Parsed {
    pub subject: String,
    /// Complete Maildir MIME structure only. Unknown for header-only/partial sources.
    pub attachment_presence: Option<bool>,
    /// Bounded, unfolded From source. Never interpret this fallback as a delivery address.
    pub sender: Option<String>,
    pub authors: Vec<Author>,
    pub text: Option<String>,
    /// Decoded source data, not plain display text. Interpreted only by the reader.
    pub html: Option<String>,
}

/// Referenced bytes from the same complete Maildir message as the projection.
/// Transfer and raster decoding are deferred until after the reader paints.
pub(super) struct InlineCidPart {
    pub cid: String,
    pub encoding: String,
    pub wire: Vec<u8>,
}

enum Body {
    Plain(String),
    Html(String),
}

#[derive(Default)]
struct Fields {
    subject: Option<String>,
    sender: Option<String>,
    media: Option<String>,
    content_id: Option<String>,
    disposition: Option<String>,
    encoding: Option<String>,
}
fn invalid_display_char(c: char) -> bool {
    (c.is_control() && c != '\t') || matches!(c, '\u{2028}' | '\u{2029}')
}

// RFC unfolding removes the newline, not the whitespace following it. Interior
// spaces can belong to a quoted local-part and affect mailbox identity.
fn address_chunk(line: &[u8], previous_len: usize) -> Option<&str> {
    let text = std::str::from_utf8(line).ok()?;
    let text = if previous_len == 0 { text.trim_start_matches([' ', '\t']) } else { text };
    (previous_len + text.len() <= MAX_FROM && !text.chars().any(invalid_display_char)).then_some(text)
}

fn append_from(field: &mut Option<String>, line: &[u8]) {
    if let Some(value) = field {
        if let Some(part) = address_chunk(line, value.len()) { value.push_str(part); }
        else { *field = None; }
    }
}

fn header_line<'a>(rest: &mut &'a [u8], budget: &mut usize) -> Option<&'a [u8]> {
    let end = rest.iter().take(*budget).position(|&b| b == b'\n')?;
    let (physical, tail) = rest.split_at(end + 1);
    *rest = tail;
    *budget -= physical.len();
    let line = &physical[..end];
    Some(line.strip_suffix(b"\r").unwrap_or(line))
}

fn headers(raw: &[u8]) -> Option<(Fields, &[u8])> {
    read_headers(raw, true, false)
}

// For embedded MIME entities only the body metadata matters. A related
// container needs direct children's Content-IDs only when a start is present.
fn part_headers(raw: &[u8], need_id: bool) -> Option<(Fields, &[u8])> {
    read_headers(raw, false, need_id)
}

fn read_headers(raw: &[u8], envelope: bool, need_id: bool) -> Option<(Fields, &[u8])> {
    let mut f = Fields::default();
    let mut value: Option<&mut String> = None;
    let (mut seen_from, mut continuing_from) = (false, false);
    let mut rest = raw;
    let mut budget = MAX_HEADERS;
    loop {
        let line = header_line(&mut rest, &mut budget)?;
        if line.is_empty() {
            return Some((f, rest));
        }
        if matches!(line.first(), Some(b' ' | b'\t')) {
            if continuing_from {
                append_from(&mut f.sender, line);
            } else if let Some(field) = value.as_deref_mut() {
                field.push(' ');
                field.push_str(std::str::from_utf8(line).ok()?.trim());
            }
            continue;
        }
        let colon = line.iter().position(|&v| v == b':')?;
        let name = &line[..colon];
        value = None;
        continuing_from = envelope && name.eq_ignore_ascii_case(b"From");
        if continuing_from {
            f.sender = (!seen_from).then(String::new);
            seen_from = true;
            append_from(&mut f.sender, &line[colon + 1..]);
            continue;
        }
        let field = if envelope && name.eq_ignore_ascii_case(b"Subject") {
            &mut f.subject
        } else if name.eq_ignore_ascii_case(b"Content-Type") {
            &mut f.media
        } else if name.eq_ignore_ascii_case(b"Content-Disposition") {
            &mut f.disposition
        } else if name.eq_ignore_ascii_case(b"Content-Transfer-Encoding") {
            &mut f.encoding
        } else if need_id && name.eq_ignore_ascii_case(b"Content-ID") {
            &mut f.content_id
        } else {
            continue;
        };
        if field.is_some() {
            return None;
        }
        value = Some(
            field.insert(
                std::str::from_utf8(&line[colon + 1..])
                    .ok()?
                    .trim()
                    .to_owned(),
            ),
        );
    }
}

#[derive(Clone, Copy)]
enum CharsetField { Word(WordField), Body }

fn charset(data: &[u8], label: &str, field: CharsetField) -> Option<String> {
    let s = match label.to_ascii_lowercase().as_str() {
        "" | "utf-8" | "utf8" => std::str::from_utf8(data).ok()?.to_owned(),
        "us-ascii" | "ascii" => {
            if !data.is_ascii() { return None; }
            std::str::from_utf8(data).ok()?.to_owned()
        }
        "iso-8859-1" | "latin1" => data.iter().map(|&v| char::from(v)).collect(),
        "windows-1252" | "cp1252" => encoding_rs::WINDOWS_1252
            .decode_without_bom_handling_and_without_replacement(data)?
            .into_owned(),
        label if matches!(field, CharsetField::Body | CharsetField::Word(WordField::Display)) => {
            let (enc, bytes) = match label {
                "utf-16" | "utf-16le" | "utf-16be" => {
                    let default = if label == "utf-16le" { encoding_rs::UTF_16LE } else { encoding_rs::UTF_16BE };
                    match encoding_rs::Encoding::for_bom(data).filter(|(enc, _)| *enc != encoding_rs::UTF_8) {
                        Some((bom, n)) if label == "utf-16" => (bom, &data[n..]),
                        Some((bom, _)) if bom != default => return None,
                        // In an explicitly endian-labelled body U+FEFF is text.
                        _ => (default, data),
                    }
                }
                _ => {
                    if label.trim_ascii() != label { return None; }
                    let enc = crate::body_decode::declared_encoding(label)?;
                    // Use the shared aliases only for the tested MIME codec families.
                    // The Web label table also folds ISO, ASCII and TIS labels into
                    // incompatible Windows encodings.
                    if ![encoding_rs::SHIFT_JIS, encoding_rs::WINDOWS_1251, encoding_rs::KOI8_R,
                        encoding_rs::BIG5, encoding_rs::GBK, encoding_rs::EUC_KR, encoding_rs::ISO_2022_JP]
                        .contains(&enc) { return None; }
                    (enc, data)
                }
            };
            enc.decode_without_bom_handling_and_without_replacement(bytes)?.into_owned()
        }
        _ => return None,
    };
    (!s.chars()
        .any(|c| c.is_control() && !matches!(c, '\r' | '\n' | '\t')))
    .then_some(s)
}

#[derive(Clone, Copy)]
enum WordField { Display, Author }

/// The transfer grammar stays strict for imported headers. Display may interpret
/// the RFC 2231 language suffix; this does not expand reply-address authority.
struct EncodedWord<'a> {
    label: &'a str,
    encoding: &'a str,
    bytes: Cow<'a, [u8]>,
}

fn encoded_word(token: &str, field: WordField) -> Option<EncodedWord<'_>> {
    let mut fields = token.strip_prefix("=?")?.strip_suffix("?=")?.splitn(3, '?');
    let (mut label, encoding, raw) = (fields.next()?, fields.next()?, fields.next()?.as_bytes());
    if matches!(field, WordField::Display) {
        label = label.split_once('*').map_or(label, |(charset, _)| charset);
        if label.is_empty() || raw.is_empty() { return None; }
    }
    let bytes = if encoding.eq_ignore_ascii_case("b") {
        Cow::Owned(base64(raw, Base64Padding::Required).ok()?)
    } else if encoding.eq_ignore_ascii_case("q") {
        quoted_printable(raw, QuotedMode::HeaderWord)?
    } else {
        return None;
    };
    Some(EncodedWord { label, encoding, bytes })
}

// As in Android's MIME reader, adjacent words can split a UTF-8 scalar.
// Consume a continuation only when the complete run decodes. On failure
// the caller keeps the original word and separators and processes its neighbour.
fn word_text<'a>(word: EncodedWord<'_>, mut tail: &'a str, field: WordField) -> Option<(String, &'a str)> {
    if matches!(field, WordField::Display)
        && (word.label.eq_ignore_ascii_case("utf-8") || word.label.eq_ignore_ascii_case("utf8"))
    {
        if let Err(err) = std::str::from_utf8(&word.bytes) {
            if err.error_len().is_some() { return None; }
            let mut bytes = word.bytes.into_owned();
            let mut valid = err.valid_up_to();
            loop {
                let next = tail.trim_start_matches([' ', '\t']);
                let end = next.find([' ', '\t']).unwrap_or(next.len());
                let more = encoded_word(&next[..end], field)?;
                if !more.label.eq_ignore_ascii_case(word.label) || !more.encoding.eq_ignore_ascii_case(word.encoding)
                    || more.bytes.is_empty() { return None; }
                bytes.extend_from_slice(&more.bytes);
                tail = &next[end..];
                match std::str::from_utf8(&bytes[valid..]) {
                    Ok(_) => return Some((charset(&bytes, word.label, CharsetField::Word(field))?, tail)),
                    Err(e) if e.error_len().is_none() => valid += e.valid_up_to(),
                    Err(_) => return None,
                }
            }
        }
    }
    Some((charset(&word.bytes, word.label, CharsetField::Word(field))?, tail))
}

fn decode_words(mut remaining: &str, field: WordField) -> String {
    let mut output = String::new();
    let mut previous_encoded = false;
    while !remaining.is_empty() && output.len() <= MAX_FROM {
        let words = remaining.trim_start_matches([' ', '\t']);
        let whitespace = &remaining[..remaining.len() - words.len()];
        let end = words.find([' ', '\t']).unwrap_or(words.len());
        let (token, tail) = words.split_at(end);
        if let Some((decoded, next)) = encoded_word(token, field).and_then(|word| word_text(word, tail, field)) {
            if !previous_encoded { output.push_str(whitespace); }
            output.push_str(&decoded);
            previous_encoded = true;
            remaining = next;
        } else {
            output.push_str(whitespace);
            output.push_str(token);
            previous_encoded = false;
            remaining = tail;
        }
    }
    output
}

fn subject(raw: String) -> String {
    const MAX_CHARS: usize = 1024;
    // The byte bound implies the character bound. Keep the unfolded buffer
    // when neither decoding nor control filtering can change it.
    if raw.len() <= MAX_CHARS && !raw.contains("=?") && !raw.chars().any(char::is_control) {
        return raw;
    }
    decode_words(&raw, WordField::Display).chars().filter(|c| !c.is_control()).take(MAX_CHARS).collect()
}

#[path = "message_sender.rs"]
mod message_sender;
pub(super) use message_sender::Author;
#[path = "message_envelope.rs"]
mod message_envelope;
pub(crate) use message_envelope::{disclose_envelope, HeaderBlock};
#[path = "message_reply.rs"]
mod message_reply;
pub(crate) use message_reply::{cached_reply, direct_reply, draft_reply};
pub(super) use message_reply::announcement_reply;

#[path = "message_framing.rs"]
mod framing;
#[path = "message_select.rs"]
mod selection;
#[path = "message_attachments.rs"]
mod attachments;

fn leaf_body(fields: &Fields, data: &[u8], media: &framing::ContentType<'_>) -> Option<Body> {
    if data.len() > MAX_TEXT * 2 {
        return None;
    }
    let kind = media.kind;
    let wrap = if kind.eq_ignore_ascii_case("text/plain") {
        Body::Plain
    } else if kind.eq_ignore_ascii_case("text/html") {
        Body::Html
    } else {
        return None;
    };
    let data = match fields
        .encoding
        .as_deref()
        .unwrap_or("7bit")
        .to_ascii_lowercase()
        .as_str()
    {
        "7bit" | "8bit" | "binary" => Cow::Borrowed(data),
        "base64" => Cow::Owned(base64(data, Base64Padding::Required).ok()?),
        "quoted-printable" => quoted_printable(data, QuotedMode::WireBody)?,
        _ => return None,
    };
    if data.len() > MAX_TEXT {
        return None;
    }
    let mut text = charset(&data, media.charset.as_deref().unwrap_or(""), CharsetField::Body)?;
    // The stored reader consumes one initial BOM when reopening UTF-8 mirror text.
    let supported = |s: &str| s.len() <= MAX_TEXT &&
        !s.strip_prefix('\u{feff}').unwrap_or(s).trim_start().starts_with("-----BEGIN PGP MESSAGE-----");
    if !supported(&text) { return None; }
    if kind.eq_ignore_ascii_case("text/plain") {
        if let Some(del_sp) = fields.media.as_deref().and_then(flowed::del_sp) {
            text = flowed::reconstruct(text, del_sp);
            if !supported(&text) { return None; }
        }
    }
    Some(wrap(text))
}

/// Rebuild only a missing display projection from complete local source. No
/// subject, address or identity fields from old messages are republished.
pub(super) fn project(raw: &[u8]) -> Option<(bool, String)> {
    let (fields, data) = part_headers(raw, false)?;
    Some(match selection::select(&fields, data)? {
        Body::Plain(text) => (false, text),
        Body::Html(html) => (true, html),
    })
}

pub(super) fn parse(raw: &[u8]) -> Parsed {
    parse_with(raw, false, selection::select)
}

/// Recheck an IMAP suffix against the same inline selection that wrote it.
/// Never treat an offset into a header or attachment as visible message text.
pub(crate) fn selected_imap_excerpt(raw: &[u8], offset: usize, body_limit: usize) -> Option<(String, bool)> {
    let suffix = raw.get(offset..)?;
    let (fields, data) = headers(raw)?;
    let (input, expected) = if suffix.len() > body_limit {
        // A partial multipart, encoded stream, flowed body or HTML document
        // is not a smaller complete message. Only the exact ordinary inline
        // plaintext root admits a prefix. select() still checks disposition.
        let media = fields.media.as_deref().unwrap_or("text/plain");
        let encoding = fields.encoding.as_deref().unwrap_or("7bit");
        if data.len() != suffix.len() || !framing::content_type(media)?.kind.eq_ignore_ascii_case("text/plain")
            || !["7bit", "8bit", "binary"].iter().any(|e| encoding.eq_ignore_ascii_case(e))
            || flowed::del_sp(media).is_some() { return None; }
        let bytes = &data[..body_limit];
        let len = match std::str::from_utf8(bytes) {
            Ok(_) => bytes.len(),
            Err(e) if e.error_len().is_none() => e.valid_up_to(),
            Err(_) => return None,
        };
        (&bytes[..len], &bytes[..len])
    } else { (data, suffix) };
    let (body, html) = match selection::select(&fields, input)? {
        Body::Plain(s) => (s, false),
        Body::Html(s) => (s, true),
    };
    (body.as_bytes() == expected).then_some((body, html))
}

pub(super) fn parse_maildir(raw: &[u8]) -> (Parsed, Vec<InlineCidPart>) {
    let mut images = Vec::new();
    let parsed = parse_with(raw, true, |fields, bytes| selection::select_maildir(fields, bytes, &mut images));
    (parsed, images)
}

fn parse_with(raw: &[u8], complete_maildir: bool, select: impl FnOnce(&Fields, &[u8]) -> Option<Body>) -> Parsed {
    let mut parsed = Parsed {
        subject: String::new(),
        attachment_presence: None,
        sender: None,
        authors: Vec::new(),
        text: None,
        html: None,
    };
    if let Some((mut fields, data)) = headers(raw) {
        parsed.subject = subject(fields.subject.take().unwrap_or_default());
        parsed.sender = fields.sender.take().and_then(|mut raw| {
            raw.truncate(raw.trim_end_matches([' ', '\t']).len());
            (!raw.is_empty()).then_some(raw)
        });
        if let Some(raw) = &parsed.sender {
            parsed.authors = message_sender::authors(raw).unwrap_or_default();
        }
        if complete_maildir && raw.len() <= MAX_TEXT {
            parsed.attachment_presence = attachments::presence(&fields, data);
        }
        match select(&fields, data) {
            Some(Body::Plain(s)) => parsed.text = Some(s),
            Some(Body::Html(s)) => parsed.html = Some(s),
            None => (),
        }
    }
    parsed
}

#[cfg(test)]
#[path = "message_tests.rs"]
mod tests;
#[cfg(test)]
#[path = "multipart_message_tests.rs"]
mod multipart_tests;
#[cfg(test)]
#[path = "message_inline_tests.rs"]
mod inline_tests;
