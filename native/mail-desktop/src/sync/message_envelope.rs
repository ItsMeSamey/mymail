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

fn envelope_fields<'a>(block: HeaderBlock<'a>, missing: u8) -> Option<([Option<Cow<'a, str>>; 7], u8)> {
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
            .filter(|&i| i == DATE || missing & (1 << i) != 0);
        if let Some(i) = active {
            let bit = 1 << i;
            // Android's MessageRepository uses the first field of each name.
            if seen & bit != 0 && (i == DATE || matches!(block, HeaderBlock::StoredFields(_))) {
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
    let Some((fields, seen)) = envelope_fields(block, missing) else {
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
        out.groups[i] = people.into_iter().map(|p| Participant {
            name: p.label.filter(|name| crate::store::show_name(name, &p.address)).unwrap_or_default(),
            address: p.address,
        }).collect();
    }
    true
}
