//! Project missing Reader detail groups from the complete selected message's root headers.
use super::{address_chunk, header_line, message_sender::mailboxes, WordField, MAX_HEADERS};
use crate::reader_envelope::{Envelope, Participant};
use std::borrow::Cow;

// Group zero is From, which the selected store already owns.
const NAMES: [&[u8]; 5] = [b"Sender", b"Reply-To", b"To", b"Cc", b"Bcc"];

fn recipient_fields(mut raw: &[u8], missing: u8) -> Option<([Option<Cow<'_, str>>; 5], u8)> {
    let mut fields: [Option<Cow<'_, str>>; 5] = Default::default();
    let mut seen = 0;
    let mut active: Option<usize> = None;
    let mut have_header = false;
    let mut budget = MAX_HEADERS;
    loop {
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
            .filter(|&i| missing & (2 << i) != 0);
        if let Some(i) = active {
            let bit = 2 << i;
            fields[i] = if seen & bit != 0 { None } else {
                address_chunk(&line[colon + 1..], 0).map(Cow::Borrowed)
            };
            seen |= bit;
        }
    }
}

pub(crate) fn disclose_recipients(raw: &[u8], mut missing: u8, mut remaining: usize, out: &mut Envelope) {
    for (i, group) in out.groups.iter().enumerate() {
        if !group.is_empty() { missing &= !(1 << i); }
    }
    if missing & 0x3e == 0 { return; }
    // A later field can invalidate an earlier one. Require the complete root
    // header block before publishing any participants.
    let Some((fields, seen)) = recipient_fields(raw, missing) else {
        out.incomplete = true;
        return;
    };
    for (i, value) in fields.into_iter().enumerate() {
        if seen & (2 << i) == 0 { continue; }
        if i == 4 && value.as_deref().is_some_and(|s| s.trim_matches([' ', '\t']).is_empty()) {
            continue; // An empty Bcc is valid.
        }
        let Some(people) = value.as_deref().and_then(|s| mailboxes(s, WordField::Display, i != 0))
            .filter(|p| p.len() <= remaining && (i != 0 || p.len() == 1)) else {
            out.incomplete = true;
            continue;
        };
        remaining -= people.len();
        out.groups[i + 1] = people.into_iter().map(|p| Participant {
            name: p.label.filter(|name| crate::store::show_name(name, &p.address)).unwrap_or_default(),
            address: p.address,
        }).collect();
    }
}
