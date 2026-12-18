//! Read the original date and missing participant groups from the selected message's root headers.
use super::{address_chunk, header_line, message_sender::mailboxes, WordField, MAX_HEADERS};
use crate::reader_envelope::{Envelope, Participant};
use std::borrow::Cow;

const NAMES: [&[u8]; 7] = [b"From", b"Sender", b"Reply-To", b"To", b"Cc", b"Bcc", b"Date"];
const DATE: usize = 6;

/// An IMAP prefix requires a blank line to prove the header is complete. Android's
/// writeHeaderTo stores only the fields, each with its own terminating newline.
#[derive(Clone, Copy)]
pub(crate) enum HeaderBlock<'a> {
    MessagePrefix(&'a [u8]),
    StoredFields(&'a [u8]),
}

fn envelope_fields<'a>(block: HeaderBlock<'a>, wanted: u8, details: bool) -> Option<([Option<Cow<'a, str>>; 7], u8)> {
    let mut raw = match block { HeaderBlock::MessagePrefix(bytes) | HeaderBlock::StoredFields(bytes) => bytes };
    let mut fields: [Option<Cow<'_, str>>; 7] = Default::default();
    let mut seen = 0;
    let mut active: Option<usize> = None;
    let mut have_header = false;
    let mut budget = MAX_HEADERS;
    loop {
        if raw.is_empty() && matches!(block, HeaderBlock::StoredFields(_)) { return Some((fields, seen)); }
        let line = header_line(&mut raw, &mut budget)?;
        if line.is_empty() { return Some((fields, seen)); }
        if matches!(line.first(), Some(b' ' | b'\t')) {
            if !have_header { return None; }
            if let Some(i) = active {
                if let Some(value) = &mut fields[i] {
                    if let Some(part) = address_chunk(line, value.len()) {
                        if value.is_empty() { *value = Cow::Borrowed(part); }
                        else { value.to_mut().push_str(part); }
                    } else { fields[i] = None; }
                }
            }
            continue;
        }
        let colon = line.iter().position(|&b| b == b':')?;
        let name = &line[..colon];
        if name.is_empty() || !name.iter().all(u8::is_ascii_graphic) { return None; }
        have_header = true;
        active = NAMES.iter().position(|n| name.eq_ignore_ascii_case(n))
            .filter(|&i| wanted & (1 << i) != 0);
        if let Some(i) = active {
            let bit = 1 << i;
            // Android's MessageRepository uses the first field of each name.
            if seen & bit != 0 && ((details && i == DATE) || matches!(block, HeaderBlock::StoredFields(_))) {
                active = None;
                continue;
            }
            fields[i] = if seen & bit != 0 { None } else {
                address_chunk(&line[colon + 1..], 0).map(Cow::Borrowed)
            };
            seen |= bit;
        }
    }
}

/// Save only the bounded recipient fields of this complete Maildir message.
/// Parse as a message prefix on both sides so duplicate fields stay ambiguous.
pub(in crate::sync) fn recipient_headers(raw: &[u8]) -> Option<Vec<u8>> {
    let (fields, seen) = envelope_fields(HeaderBlock::MessagePrefix(raw), 0b11_1000, true)?;
    let mut header = Vec::new();
    let mut count = 0;
    for i in 3..=5 {
        if seen & (1 << i) == 0 { continue; }
        let value = fields[i].as_deref()?;
        if i == 5 && value.trim_matches([' ', '\t']).is_empty() { continue; }
        count += mailboxes(value, WordField::Display, true)?.len();
        if count > 128 { return None; }
        header.extend_from_slice(NAMES[i]);
        header.extend_from_slice(b": ");
        header.extend_from_slice(value.as_bytes());
        header.extend_from_slice(b"\r\n");
    }
    header.extend_from_slice(b"\r\n");
    (count > 0 && header.len() <= MAX_HEADERS).then_some(header)
}

/// A fresh Inbox row can show the original Sender when From is absent or blank.
/// The result is display text only, never a From tuple or a recipient for an action.
pub(super) fn sender_label(raw: &[u8]) -> Option<String> {
    let ([from, sender, ..], seen) = envelope_fields(HeaderBlock::MessagePrefix(raw), 3, false)?;
    if seen & 1 != 0 && !from.as_deref()?.trim_matches([' ', '\t']).is_empty() { return None; }
    let mut people = mailboxes(sender.as_deref()?, WordField::Display, false)?;
    if people.len() != 1 { return None; }
    let person = people.pop()?;
    Some(person.label.filter(|name| crate::store::show_name(name, &person.address)).unwrap_or(person.address))
}

fn participants(people: Vec<super::Author>) -> Vec<Participant> {
    people.into_iter().map(|p| Participant {
        name: p.label.filter(|n| crate::store::show_name(n, &p.address)).unwrap_or_default(),
        address: p.address,
    }).collect()
}

/// A quote uses original author fields, not the envelope routing groups. Only
/// a complete IMAP source may supply a date; imported account time-zone policy is unknown.
pub(crate) fn original_reply_people(block: HeaderBlock<'_>) -> Option<(Vec<Participant>, Option<i64>)> {
    let imap = matches!(block, HeaderBlock::MessagePrefix(_));
    let ([from, sender, _, _, _, _, date], seen) = envelope_fields(block, 3 | (u8::from(imap) << DATE), false)?;
    let chosen = match from.as_deref() {
        Some(text) if !text.trim_matches([' ', '\t']).is_empty() => text,
        None if seen & 1 != 0 => return None, // Oversized, invalid, or duplicated original From.
        _ => sender.as_deref()?,
    };
    let authors = participants(mailboxes(chosen, WordField::Display, false)?);
    let instant = date.and_then(|value| crate::sync::date_header_millis(value.as_bytes()));
    (!authors.is_empty()).then_some((authors, instant))
}

/// A complete header is authoritative even when an individual role is empty
/// or unreadable. Only a structurally incomplete block permits list fallback.
pub(crate) fn disclose_envelope(block: HeaderBlock<'_>, mut missing: u8, mut remaining: usize, out: &mut Envelope) -> bool {
    for (i, group) in out.groups.iter().enumerate() {
        if !group.is_empty() { missing &= !(1 << i); }
    }
    missing &= match block {
        HeaderBlock::MessagePrefix(_) => 0b11_1110, // The mirror owns From separately.
        HeaderBlock::StoredFields(_) => 0b11_1111,
    };
    // A later field can invalidate an earlier one. Require the complete root
    // header block before publishing any fields.
    let Some((fields, seen)) = envelope_fields(block, missing | (1 << DATE), true) else {
        out.incomplete = true;
        return false;
    };
    let [from, sender, reply_to, to, cc, bcc, date] = fields;
    if date.is_none() && seen & (1 << DATE) != 0 { out.incomplete = true; }
    out.date_header = Some(date.unwrap_or_default().into_owned());
    for (i, value) in [from, sender, reply_to, to, cc, bcc].into_iter().enumerate() {
        if seen & (1 << i) == 0 { continue; }
        if i == 5 && value.as_deref().is_some_and(|s| s.trim_matches([' ', '\t']).is_empty()) {
            continue; // An empty Bcc is valid.
        }
        let Some(mut people) = value.as_deref().and_then(|s| mailboxes(s, WordField::Display, i >= 2)) else {
            out.incomplete = true;
            continue;
        };
        if i == 1 && matches!(block, HeaderBlock::StoredFields(_)) { people.truncate(1); }
        if people.len() > remaining || (i == 1 && people.len() != 1) {
            out.incomplete = true;
            continue;
        }
        remaining -= people.len();
        out.groups[i] = participants(people);
    }
    true
}

#[cfg(test)]
mod reply_origin_tests {
    use super::*;

    #[test]
    fn absent_author_may_use_original_sender_but_ambiguous_or_truncated_from_cannot() {
        let fallback = b"Sender: Origin <origin@example.invalid>\r\nReply-To: route@example.invalid\r\nBcc: private@example.invalid\r\n";
        let (authors, date) = original_reply_people(HeaderBlock::StoredFields(fallback)).unwrap();
        assert_eq!(authors.len(), 1);
        assert_eq!(authors[0].address, "origin@example.invalid");
        assert_eq!(date, None);
        assert!(original_reply_people(HeaderBlock::MessagePrefix(fallback)).is_none()); // No terminating blank line.
        let ambiguous = b"From: first@example.invalid\r\nFrom: second@example.invalid\r\nSender: fallback@example.invalid\r\n\r\n";
        assert!(original_reply_people(HeaderBlock::MessagePrefix(ambiguous)).is_none());
        assert!(original_reply_people(HeaderBlock::StoredFields(b"Reply-To: recipient@example.invalid\r\nBcc: other@example.invalid\r\n")).is_none());
    }
}

#[cfg(test)]
mod recipient_projection_tests {
    use super::*;

    #[test]
    fn all_three_roles_share_the_parser_bounds_and_only_recipient_fields_survive() {
        let group = vec!["who@example.invalid"; 32].join(", ");
        let message = format!("Date: undecodable\x01\r\nTo: {group}\r\nCc: {group}\r\nBcc: {group}\r\n\r\nBody");
        let projected = recipient_headers(message.as_bytes()).unwrap();
        assert!(projected.starts_with(b"To: ") && projected.ends_with(b"\r\n\r\n"));
        let mut envelope = Envelope::default();
        assert!(disclose_envelope(HeaderBlock::MessagePrefix(&projected), 0b11_1000, 128, &mut envelope));
        assert!(!envelope.incomplete);
        assert_eq!(envelope.groups[3..].iter().map(Vec::len).collect::<Vec<_>>(), [32,32,32]);
        for bad in [
            format!("To: {group}\r\nCc: {group}\r\nBcc: {group}, extra@example.invalid\r\n\r\n"),
            format!("To: {group}\r\nCc: x@example.invalid\r\nCc: y@example.invalid\r\n\r\n"),
            format!("To: {group}\r\n"),
        ] { assert!(recipient_headers(bad.as_bytes()).is_none()); }
    }
}
