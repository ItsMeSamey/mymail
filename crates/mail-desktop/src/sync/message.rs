//! Conservative inline display projection; the source retains the full MIME message.
use crate::body_decode::{base64, quoted_printable, Base64Padding, QuotedMode};
use crate::flowed;
use std::borrow::Cow;
use mail_backend::mime_structure::{
    address_chunk, framing, header_line, invalid_header_char as invalid_display_char, part_headers,
    preview_part, Fields, Root, MAX_COMPLETE, MAX_FROM, MAX_HEADERS,
};

const MAX_TEXT: usize = 1024 * 1024;
pub(super) struct Parsed {
    pub subject: String,
    /// Known only from complete MIME structure; never inferred from a prefix.
    pub attachment_presence: Option<bool>,
    /// Unfolded From, or a passive Sender label for a freshly indexed message. Never route this text.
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
        "euc-jp" if matches!(field, CharsetField::Body | CharsetField::Word(WordField::Display)) =>
            crate::body_decode::strict_euc_jp(data)?.into_owned(),
        "euc-kr" if matches!(field, CharsetField::Body | CharsetField::Word(WordField::Display)) =>
            crate::body_decode::strict_euc_kr(data)?.into_owned(),
        label @ ("utf-16" | "utf-16le" | "utf-16be")
            if matches!(field, CharsetField::Body | CharsetField::Word(WordField::Display)) =>
                crate::body_decode::strict_utf16(label, data)?.into_owned(),
        label if matches!(field, CharsetField::Body | CharsetField::Word(WordField::Display)) => {
            if label.trim_ascii() != label { return None; }
            if let Some(codec) = crate::body_decode::Utf32::declared(label) {
                codec.text(data)?
            } else if let Some(codec) = crate::body_decode::legacy_display_encoding(label).filter(|_| matches!(field, CharsetField::Body)) {
                codec.decode(data)?.into_owned()
            } else {
                let enc = if matches!(field, CharsetField::Body) {
                    crate::body_decode::declared_body_encoding(label)
                } else {
                    crate::body_decode::declared_encoding(label)
                }?;
                // Body support must not change the admitted author or reply identities.
                if !crate::body_decode::is_mail_display_codec(enc) { return None; }
                enc.decode_without_bom_handling_and_without_replacement(data)?.into_owned()
            }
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

#[derive(Clone, Copy)]
enum SubjectUse { Complete, Recovery }

/// Import requires intact transfer payloads. The stock word grouper can then
/// join split scalars and stateful charsets, without accepting its lenient
/// display-only base64 recovery. Address/routing fields do not use this path.
fn intact_subject_transfers(mut tail: &str, usage: SubjectUse) -> Option<()> {
    while let Some((_, word)) = tail.split_once("=?") {
        let (name, rest) = word.split_once('?')?;
        let (_, payload) = rest.split_once('?')?;
        let (wire, next) = payload.split_once("?=")?;
        if !name.bytes().all(|b| b.is_ascii_graphic()) ||
            !wire.bytes().all(|b| b.is_ascii_graphic() && b != b'?') { return None; }
        let start = tail.len() - word.len() - 2;
        let encoded = encoded_word(&tail[start..tail.len() - next.len()], WordField::Display)?;
        if (encoded.label.eq_ignore_ascii_case("us-ascii") || encoded.label.eq_ignore_ascii_case("ascii")
            || encoded.label == "0") && !encoded.bytes.is_ascii() { return None; }
        // In the display recovery path an unknown charset is a boundary even
        // without intervening literal text. The strict decoder still decides
        // whether any recognized byte sequence can actually be decoded.
        if matches!(usage, SubjectUse::Recovery) && encoded.label != "0"
            && crate::body_decode::declared_encoding(encoded.label).is_none()
            && crate::body_decode::Utf32::declared(encoded.label).is_none() {
            return None;
        }
        tail = next;
    }
    Some(())
}

fn complete_subject_words(raw: &str, usage: SubjectUse) -> Option<String> {
    intact_subject_transfers(raw, usage)?;
    let decoded = flowed::decode_import_words(raw)?;
    (!decoded.chars().any(invalid_display_char)).then_some(decoded)
}

fn checked_subject(raw: String, byte_limit: usize) -> Option<String> {
    if raw.len() > byte_limit || raw.chars().any(invalid_display_char) { return None; }
    let value = if raw.contains("=?") { complete_subject_words(&raw, SubjectUse::Complete)? } else { raw };
    // Only the wire is syntax. Text produced by a validated word is not another header to decode.
    (value.len() <= byte_limit &&
        !value.chars().any(|c| c.is_control() || matches!(c, '\u{2028}'|'\u{2029}'))).then_some(value)
}

/// Compose shares the strict decoder for complete source words, not the Inbox's
/// display recovery. A lossy or incomplete subject cannot seed an editor.
pub(crate) fn forward_subject(raw: String) -> Option<String> {
    checked_subject(raw, MAX_FROM)
}

/// A selected reader may display a complete retained Subject, even
/// when it is too large to use for Forward. Literal tabs match the Inbox's
/// single-line presentation; a control produced by an encoded word is rejected.
pub(crate) fn reader_subject(raw: String) -> Option<String> {
    let raw = if raw.contains('\t') { raw.replace('\t', " ") } else { raw };
    checked_subject(raw, MAX_HEADERS)
}

/// The list can show a damaged word literally; it must not break the decoding
/// of an independent run elsewhere in the same title. Forward never uses this
/// recovery. Keep separators from the wire instead of splitting and rejoining.
fn recover_subject_words(raw: &str) -> String {
    fn append_run(output: &mut String, run: &str) {
        if !run.contains("=?") { output.push_str(run); }
        else if let Some(decoded) = complete_subject_words(run, SubjectUse::Complete) { output.push_str(&decoded); }
        else { output.push_str(&decode_words(run, WordField::Display)); }
    }
    let mut output = String::new();
    let (mut start, mut pos) = (0, 0);
    for part in raw.split_inclusive([' ', '\t']) {
        let token = part.trim_end_matches([' ', '\t']);
        if !token.is_empty() && (!token.contains("=?") || intact_subject_transfers(token, SubjectUse::Recovery).is_none()) {
            append_run(&mut output, &raw[start..pos]);
            output.push_str(token);
            if output.len() > MAX_FROM { return output; }
            start = pos + token.len();
        }
        pos += part.len();
    }
    append_run(&mut output, &raw[start..]);
    output
}

fn subject(mut raw: String) -> String {
    use crate::store::FEED_SUBJECT_CHARS;
    // Keep folded words separated in a single-line list. Decoded controls
    // still go through the display filter; only literal header tabs are WSP.
    if raw.contains('\t') { raw = raw.replace('\t', " "); }
    // The byte bound implies the character bound. Keep the unfolded buffer
    // when neither decoding nor control filtering can change it.
    if raw.len() <= FEED_SUBJECT_CHARS && !raw.contains("=?") && !raw.chars().any(char::is_control) {
        return raw;
    }
    let text = if raw.contains("=?") {
        complete_subject_words(&raw, SubjectUse::Complete).unwrap_or_else(|| recover_subject_words(&raw))
    } else { raw };
    text.chars().filter(|c| !c.is_control()).take(FEED_SUBJECT_CHARS).collect()
}

#[path = "message_sender.rs"]
mod message_sender;
pub(super) use message_sender::Author;
#[path = "message_envelope.rs"]
mod message_envelope;
pub(super) use message_envelope::recipient_headers;
pub(crate) use message_envelope::{disclose_envelope, original_reply_people, HeaderBlock};
#[path = "message_reply.rs"]
mod message_reply;
pub(crate) use message_reply::{cached_recipients, cached_reply, direct_reply, draft_reply, maildir_import_reply};
pub(super) use message_reply::announcement_reply;

#[path = "message_select.rs"]
mod selection;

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
    let label = media.charset.as_deref().or_else(|| {
        if kind.eq_ignore_ascii_case("text/html") && encoding_rs::Encoding::for_bom(&data).is_none() {
            crate::body_decode::html_charset(&data)
        } else { None }
    });
    let mut text = charset(&data, label.unwrap_or(""), CharsetField::Body)?;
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

/// The selected-only fallback needs to know whether to schedule image work.
/// Keep only the winning scope's existence, not its bytes, across first paint.
pub(crate) fn cached_reader_projection(raw: &[u8]) -> Option<(bool, String, bool)> {
    let (fields, data) = part_headers(raw, false)?;
    let mut siblings = Vec::new();
    Some(match selection::with_scope(&fields, data, &mut siblings)? {
        Body::Plain(text) => (false, text, false),
        Body::Html(html) => (true, html, !siblings.is_empty()),
    })
}

/// Re-select the complete active original under a fresh read pin after paint.
/// A canonical stored projection must match byte-for-byte. The fallback has no
/// stored projection; both passes use the same selector, revision and original.
pub(crate) fn cached_reader_images(raw: &[u8], expected: Option<&[u8]>, slots: Vec<String>,
    active: &mut impl FnMut() -> bool, image: &mut impl FnMut(&str, &str, &[u8])) -> Option<()> {
    let (fields, data) = part_headers(raw, false)?;
    let mut siblings = Vec::new();
    let Body::Html(html) = selection::with_scope(&fields, data, &mut siblings)? else { return None };
    if expected.is_some_and(|stored| stored != html.as_bytes()) || !active() { return None; }
    drop(html);
    selection::visit_images(&siblings, slots, active, image)
}

pub(super) fn parse(raw: &[u8]) -> Parsed {
    parse_root(Root::prefix(raw), Some(raw), selection::select)
}

/// Historical repairs must compare the original From projection, without inventing a Sender.
pub(super) fn parse_historical(raw: &[u8]) -> Parsed {
    parse_root(Root::prefix(raw), None, selection::select)
}

/// A verified complete source, without Maildir's inline resource retention.
#[cfg(test)]
pub(super) fn parse_complete(raw: &[u8]) -> Parsed {
    parse_cached(raw, None)
}

pub(super) fn parse_cached(raw: &[u8], inbox: Option<&mut Inbox<'_>>) -> Parsed {
    parse_root(Root::complete(raw), Some(raw), |fields, bytes| selection::ingest(fields, bytes, None, inbox))
}

/// Decode only the portable Inbox selector's chosen representation. Do not
/// reinterpret decode failure as permission to inspect any sibling body.
fn inbox_body(fields: Fields, data: &[u8]) -> Option<Body> {
    let preview_part::TextPart { fields, body } = preview_part::select(fields, data)?;
    let media = framing::content_type(fields.media.as_deref().unwrap_or("text/plain"))?;
    leaf_body(&fields, body, &media)
}

/// Reuse a *decode*, never a selection. The preview and reader each make
/// their original independent eligibility and ordering decisions. A successful
/// decode may move once, for exactly the same input bytes and codec fields.
pub(super) struct Inbox<'a> {
    pub excerpt: String,
    reuse: Option<Decoded<'a>>,
}

struct Decoded<'a> {
    bytes: &'a [u8],
    media: Option<String>,
    encoding: Option<String>,
    body: Body,
}

impl Decoded<'_> {
    fn matches(&self, fields: &Fields, data: &[u8]) -> bool {
        std::ptr::eq(self.bytes, data) && self.media == fields.media && self.encoding == fields.encoding
    }
}

pub(super) fn prepare_inbox<'a>(raw: &'a [u8], budget: &mut usize) -> Inbox<'a> {
    let empty = || Inbox { excerpt: String::new(), reuse: None };
    let Some(part) = mail_backend::message_domain::preview_part(raw) else { return empty() };
    let Some(media) = framing::content_type(part.fields.media.as_deref().unwrap_or("text/plain")) else {
        return empty();
    };
    let Some(body) = leaf_body(&part.fields, part.body, &media) else { return empty() };
    let (text, html) = match &body {
        Body::Plain(text) => (text, false),
        Body::Html(text) => (text, true),
    };
    let excerpt = excerpt(text, html);
    let cost = text.capacity()
        .saturating_add(part.fields.media.as_ref().map_or(0, String::capacity))
        .saturating_add(part.fields.encoding.as_ref().map_or(0, String::capacity));
    let reuse = if let Some(left) = budget.checked_sub(cost) {
        *budget = left;
        Some(Decoded { bytes: part.body, media: part.fields.media, encoding: part.fields.encoding, body })
    } else { None };
    Inbox { excerpt, reuse }
}

fn excerpt(text: &str, html: bool) -> String {
    let text = text.strip_prefix('\u{feff}').unwrap_or(text);
    if text.contains('\0') { return String::new(); }
    mail_backend::inbox_preview(text, html, |s| {
        mail_reader_document::ReaderDocument::from_html_with_image_label(s, crate::catalog::reader_image_label())
            .ok().map(|doc| doc.text)
    }).unwrap_or_default()
}

/// Recheck an IMAP suffix against the same inline selection that wrote it.
/// Never treat an offset into a header or attachment as visible message text.
pub(crate) fn selected_imap_excerpt(raw: &[u8], offset: usize, body_limit: usize) -> Option<(String, bool)> {
    let suffix = raw.get(offset..)?;
    let Root { fields, body: data, .. } = Root::prefix(raw)?;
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
    // A real complete root suffix can use the separate Inbox selector, but
    // never grant authority to an offset inside a MIME entity or its epilogue.
    // Historical multipart offsets still have to match the rich projection
    // that originally wrote them. The large plain prefix retains its old path.
    let standalone = suffix.len() <= body_limit && raw.len() <= MAX_COMPLETE
        && core::ptr::eq(data, suffix)
        && framing::content_type(fields.media.as_deref().unwrap_or("text/plain"))
            .is_some_and(|m| ["text/plain", "text/html"].iter().any(|t| m.kind.eq_ignore_ascii_case(t)));
    let selected = if standalone { inbox_body(fields, data) } else { selection::select(&fields, input) };
    let (body, html) = match selected? {
        Body::Plain(s) => (s, false),
        Body::Html(s) => (s, true),
    };
    (body.as_bytes() == expected).then_some((body, html))
}

#[cfg(test)]
pub(super) fn parse_maildir(raw: &[u8]) -> (Parsed, Vec<InlineCidPart>) {
    parse_maildir_cached(raw, None)
}

pub(super) fn parse_maildir_cached(raw: &[u8], inbox: Option<&mut Inbox<'_>>) -> (Parsed, Vec<InlineCidPart>) {
    let mut images = Vec::new();
    let parsed = parse_root(Root::complete(raw), Some(raw),
        |fields, bytes| selection::ingest(fields, bytes, Some(&mut images), inbox));
    (parsed, images)
}

fn parse_root(root: Option<Root<'_>>, fresh_headers: Option<&[u8]>, select: impl FnOnce(&Fields, &[u8]) -> Option<Body>) -> Parsed {
    let mut parsed = Parsed {
        subject: String::new(),
        attachment_presence: None,
        sender: None,
        authors: Vec::new(),
        text: None,
        html: None,
    };
    if let Some(Root { mut fields, body: data, attachment_count }) = root {
        // The published mirror column is a boolean, not a count.
        parsed.attachment_presence = attachment_count.map(|count| count != 0);
        parsed.subject = subject(fields.subject.take().unwrap_or_default());
        parsed.sender = fields.sender.take().and_then(|mut raw| {
            raw.truncate(raw.trim_end_matches([' ', '\t']).len());
            (!raw.is_empty()).then_some(raw)
        });
        if let Some(raw) = &parsed.sender {
            parsed.authors = message_sender::authors(raw).unwrap_or_default();
        } else {
            parsed.sender = fresh_headers.and_then(message_envelope::sender_label);
        }
        match select(&fields, data) {
            Some(Body::Plain(s)) => parsed.text = Some(s),
            Some(Body::Html(s)) => parsed.html = Some(s),
            None => (),
        }
    }
    parsed
}

#[test]
fn inbox_decode_reuse_never_overrides_the_rich_selector() {
    let plain = b"Content-Type: text/plain\r\nContent-Transfer-Encoding: base64\r\n\r\nSGVsbG8=";
    let mut capacity = MAX_TEXT;
    let mut inbox = prepare_inbox(plain, &mut capacity);
    assert!(inbox.reuse.is_some());
    assert_eq!(parse_cached(plain, Some(&mut inbox)).text.as_deref(), Some("Hello"));
    assert!(inbox.reuse.is_none());
    let uncached = prepare_inbox(plain, &mut 0);
    assert!(uncached.reuse.is_none());
    assert_eq!(inbox.excerpt, uncached.excerpt);

    let choices = b"Content-Type: multipart/alternative; boundary=m\r\n\r\n--m\r\nContent-Type: text/plain\r\n\r\nList text\r\n--m\r\nContent-Type: text/html\r\n\r\n<p>Reader text</p>\r\n--m--\r\n";
    let mut inbox = prepare_inbox(choices, &mut capacity);
    assert!(inbox.excerpt.contains("List text"));
    let body = parse_cached(choices, Some(&mut inbox));
    assert_eq!(body.html.as_deref(), Some("<p>Reader text</p>"));
    assert!(inbox.reuse.is_some());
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
