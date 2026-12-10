//! Bounded MIME structure shared by complete-message ingestion and body selection.
//! The caller owns transport, envelope interpretation, payload decoding and rendering.
use alloc::{borrow::ToOwned, string::String};

mod attachments;
pub mod framing;
pub mod preview_part;

pub const MAX_HEADERS: usize = 64 * 1024;
pub const MAX_FROM: usize = 4096;
pub const MAX_PARTS: usize = 128;
pub const MAX_DEPTH: usize = 8;
pub const MAX_COMPLETE: usize = 1 << 20;

/// Parsed once from the caller's original bytes; the body is never copied.
/// Attachment classification never runs on a prefix, even if it happens to end
/// at a syntactically valid MIME boundary.
pub struct Root<'a> {
    pub fields: Fields,
    pub body: &'a [u8],
    /// Exact number of non-viewable parts for the attachment-only Mail extractor.
    pub attachment_count: Option<usize>,
}

impl<'a> Root<'a> {
    pub fn prefix(raw: &'a [u8]) -> Option<Self> {
        let (fields, body) = read_headers(raw, true, false)?;
        Some(Self { fields, body, attachment_count: None })
    }

    /// Caller has verified that the full original message is present.
    pub fn complete(raw: &'a [u8]) -> Option<Self> {
        let mut root = Self::prefix(raw)?;
        if raw.len() <= MAX_COMPLETE {
            root.attachment_count = attachments::count(&root.fields, root.body);
        }
        Some(root)
    }
}

/// Raw unfolded fields, not validated addresses or decoded display text.
#[derive(Default)]
pub struct Fields {
    pub subject: Option<String>,
    pub sender: Option<String>,
    pub media: Option<String>,
    pub content_id: Option<String>,
    pub disposition: Option<String>,
    pub encoding: Option<String>,
}
/// Reject control and line separator characters in a raw displayed header field.
pub fn invalid_header_char(c: char) -> bool {
    (c.is_control() && c != '\t') || matches!(c, '\u{2028}' | '\u{2029}')
}

/// RFC unfolding removes the newline, not the whitespace following it. This
/// bounds raw field bytes without parsing or granting authority to an address.
pub fn address_chunk(line: &[u8], previous_len: usize) -> Option<&str> {
    let text = core::str::from_utf8(line).ok()?;
    let text = if previous_len == 0 { text.trim_start_matches([' ', '\t']) } else { text };
    (text.len() <= MAX_FROM.checked_sub(previous_len)? && !text.chars().any(invalid_header_char)).then_some(text)
}

fn append_from(field: &mut Option<String>, line: &[u8]) {
    if let Some(value) = field {
        if let Some(part) = address_chunk(line, value.len()) { value.push_str(part); }
        else { *field = None; }
    }
}

/// Match MimeHeader.RawField.value followed by MimeUtility.unfold: trim the
/// entire value once, then remove line endings, not the whitespace at a fold.
pub fn unfolded_subject(field: &[u8]) -> Option<String> {
    let text = core::str::from_utf8(field).ok()?.trim_matches(|c: char|
        (c.is_whitespace() && c != '\u{85}') || matches!(c, '\u{1c}'..='\u{1f}'));
    Some(if text.contains(['\r', '\n']) { text.replace(['\r', '\n'], "") } else { text.to_owned() })
}

/// Consume one terminated physical header line within the caller's shared byte budget.
pub fn header_line<'a>(rest: &mut &'a [u8], budget: &mut usize) -> Option<&'a [u8]> {
    let end = rest.iter().take(*budget).position(|&b| b == b'\n')?;
    let (physical, tail) = rest.split_at(end + 1);
    *rest = tail;
    *budget -= physical.len();
    let line = &physical[..end];
    Some(line.strip_suffix(b"\r").unwrap_or(line))
}

/// Read MIME body headers without interpreting envelope fields. Request Content-ID
/// only when selecting the named root or referenced resources of a related part.
pub fn part_headers(raw: &[u8], need_id: bool) -> Option<(Fields, &[u8])> {
    read_headers(raw, false, need_id)
}

fn read_headers(raw: &[u8], envelope: bool, need_id: bool) -> Option<(Fields, &[u8])> {
    let mut f = Fields::default();
    let mut value: Option<&mut String> = None;
    let mut subject: Option<core::ops::Range<usize>> = None;
    let mut continuing_subject = false;
    let (mut seen_from, mut continuing_from) = (false, false);
    let mut rest = raw;
    let mut budget = MAX_HEADERS;
    loop {
        let start = raw.len() - rest.len();
        let line = header_line(&mut rest, &mut budget)?;
        if line.is_empty() {
            if let Some(span) = subject { f.subject = Some(unfolded_subject(&raw[span])?); }
            return Some((f, rest));
        }
        if matches!(line.first(), Some(b' ' | b'\t')) {
            if continuing_subject {
                subject.as_mut()?.end = start + line.len();
            } else if continuing_from {
                append_from(&mut f.sender, line);
            } else if let Some(field) = value.as_deref_mut() {
                field.push(' ');
                field.push_str(core::str::from_utf8(line).ok()?.trim());
            }
            continue;
        }
        let colon = line.iter().position(|&v| v == b':')?;
        let name = &line[..colon];
        value = None;
        continuing_subject = envelope && name.eq_ignore_ascii_case(b"Subject");
        if continuing_subject {
            if subject.replace(start + colon + 1..start + line.len()).is_some() { return None; }
            continue;
        }
        continuing_from = envelope && name.eq_ignore_ascii_case(b"From");
        if continuing_from {
            f.sender = (!seen_from).then(String::new);
            seen_from = true;
            append_from(&mut f.sender, &line[colon + 1..]);
            continue;
        }
        let field = if name.eq_ignore_ascii_case(b"Content-Type") {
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
                core::str::from_utf8(&line[colon + 1..])
                    .ok()?
                    .trim()
                    .to_owned(),
            ),
        );
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec;

    #[test]
    fn subject_trims_once_while_mime_parameters_keep_their_own_folding_rules() {
        let raw = b"From: Writer <w@example.invalid>\r\nSubject: \r\n \t A  \r\n \tB  \r\nContent-Type: text/plain;\r\n \tcharset=utf-8\r\n\r\nBody";
        let parsed = Root::prefix(raw).unwrap();
        assert_eq!(parsed.fields.subject.as_deref(), Some("A   \tB"));
        assert_eq!(parsed.fields.sender.as_deref(), Some("Writer <w@example.invalid>"));
        assert_eq!(parsed.fields.media.as_deref(), Some("text/plain; charset=utf-8"));
        assert_eq!(parsed.body, b"Body");
        assert!(Root::prefix(b"Subject:\r\n blank\r\nsUbJeCt: second\r\n\r\n").is_none());
        assert_eq!(unfolded_subject("\u{1c}\u{a0}inner\u{a0}\u{1f}".as_bytes()).as_deref(), Some("inner"));
        assert_eq!(unfolded_subject("\u{85}inner\u{85}".as_bytes()).as_deref(), Some("\u{85}inner\u{85}"));
    }

    #[test]
    fn complete_and_prefix_share_envelope_policy_but_only_complete_classifies() {
        let raw = b"Subject: Folded\r\n subject\r\nFrom: user@example.invalid\r\nFrom: duplicate\r\nContent-Type: image/png\r\n\r\n\xff";
        let root = Root::complete(raw).unwrap();
        assert_eq!(root.fields.subject.as_deref(), Some("Folded subject"));
        assert!(root.fields.sender.is_none());
        assert_eq!(root.body.as_ptr(), raw[raw.len() - 1..].as_ptr());
        assert_eq!(root.attachment_count, Some(1));
        let prefix = Root::prefix(raw).unwrap();
        assert_eq!(prefix.body.as_ptr(), root.body.as_ptr());
        assert_eq!(prefix.fields.subject, root.fields.subject);
        assert_eq!(prefix.attachment_count, None);
        let repeated = b"Subject: A\nSubject: B\nContent-Type: image/png\n\nbody";
        assert!(Root::complete(repeated).is_none());
        // Nested envelopes aren't promoted to root display fields.
        let (part, _) = part_headers(repeated, false).unwrap();
        assert!(part.subject.is_none());
        assert_eq!(part.media.as_deref(), Some("image/png"));
    }

    #[test]
    fn complete_size_boundary_keeps_envelope_but_never_infers_a_partial_negative() {
        let mut raw = vec![b'x'; MAX_COMPLETE];
        raw[0] = b'\n';
        assert_eq!(Root::complete(&raw).unwrap().attachment_count, Some(0));
        raw.push(b'x');
        assert_eq!(Root::complete(&raw).unwrap().attachment_count, None);
    }
}
