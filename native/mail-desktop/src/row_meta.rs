//! Presentation fields from the account database. Dates stay in epoch
//! milliseconds; each host formats them in its own locale and time zone.
use super::{list_title, MessageRow};
use crate::reader_envelope::Participant;
use std::borrow::Cow;

#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct RowMeta {
    pub sender: String,
    pub address: String,
    pub(crate) missing_sender: bool,
    // Absent: incoming or unverified. Empty: a verified outgoing row with no To.
    pub(crate) recipients: Option<Box<[Participant]>>,
    pub timestamp_ms: Option<i64>,
    pub read: Option<bool>,
    pub starred: Option<bool>,
    pub has_attachments: bool,
    pub(crate) status: RowStatus,
    pub preview: String,
    pub(crate) encrypted_preview: bool,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub(crate) enum RowStatus { #[default] None, Answered, Forwarded, Both }

impl RowStatus {
    fn from_pair(answered: bool, forwarded: bool) -> Self {
        match (answered, forwarded) {
            (false, false) => Self::None, (true, false) => Self::Answered,
            (false, true) => Self::Forwarded, (true, true) => Self::Both,
        }
    }

    pub(super) fn from_source(flags: u8) -> Self {
        Self::from_pair(flags & crate::sync::REPLIED != 0, flags & crate::sync::PASSED != 0)
    }

    pub(crate) fn from_plan(plan: u32) -> Self {
        // The shared projection packs the status-icon index into low-word bits 3–4.
        Self::from_pair(plan & (1 << 3) != 0, plan & (1 << 4) != 0)
    }

}

/// Stock Inbox preview-lines choices. Zero hides the excerpt, not the secondary lead.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct PreviewLines(u8);

impl PreviewLines {
    pub(crate) const fn new(lines: u8) -> Option<Self> {
        if lines <= 6 { Some(Self(lines)) } else { None }
    }

    pub(crate) const fn get(self) -> u8 { self.0 }
}

impl Default for PreviewLines {
    fn default() -> Self { Self(2) }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct InboxAppearance {
    pub(crate) show_correspondent_names: bool,
    pub(crate) sender_first: bool,
    pub(crate) preview_lines: PreviewLines,
    pub(crate) date_format: crate::calendar::InboxDateFormat,
}

impl Default for InboxAppearance {
    fn default() -> Self {
        Self { show_correspondent_names: true, sender_first: false, preview_lines: Default::default(), date_format: Default::default() }
    }
}

pub(crate) struct InboxPresentation<'a> {
    pub(crate) subject: Cow<'a, str>,
    pub(crate) sender: Cow<'a, str>,
    pub(crate) separator: &'static str,
    pub(crate) excerpt: &'a str,
    pub(crate) plan: u32,
    pub(crate) lines: i32,
}



/// Admit only original From tuples for which the compact display keeps both complete names.
pub(super) fn checked_sender_key(data: &[u8], names: bool) -> Option<String> {
    if data.contains(&0) { return None; }
    let first = first_packed(data);
    let person = typed_first_packed(data)?;
    let (email,label) = packed_tuple(first);
    let raw_name = std::str::from_utf8(label).ok()?;
    let raw_address = std::str::from_utf8(email).ok()?;
    let expected = if raw_name.is_empty() || spoof_name(raw_name) {
        raw_address
    } else { raw_name };
    // A stored sort key must already be the exact trimmed display string.
    // Directional controls would be escaped by the legacy renderer.
    let display = |value: &str| value.trim().len() == value.len() && !value.contains(|c|
        matches!(c, '\u{061c}' | '\u{200e}' | '\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}'));
    let named = if person.name.trim().is_empty() { &person.address } else { &person.name };
    if named.trim() != expected || person.address.trim() != raw_address || !display(expected) || !display(raw_address) {
        return None;
    }
    Some(if names { expected } else { raw_address }.to_owned())
}

pub(super) fn single_line_subject(raw: &str) -> Cow<'_, str> {
    let line_break = |c: char| c.is_control() || matches!(c, '\u{2028}' | '\u{2029}');
    if !raw.contains(line_break) { return Cow::Borrowed(raw); }

    // Fold each control run to a space unless adjacent whitespace already
    // separates the text. Preserve ordinary spacing, including at the edges.
    let mut inline = String::with_capacity(raw.len());
    let mut pending = false;
    for c in raw.chars() {
        if line_break(c) { pending = true; continue; }
        if pending && !c.is_whitespace() && !inline.ends_with(char::is_whitespace) {
            inline.push(' ');
        }
        pending = false;
        inline.push(c);
    }
    if pending && !inline.ends_with(char::is_whitespace) { inline.push(' '); }
    Cow::Owned(inline)
}

impl MessageRow {
    pub(crate) fn display_subject<'a>(&'a self, no_subject: &'a str) -> Cow<'a, str> {
        if self.1.is_empty() { Cow::Borrowed(no_subject) } else { single_line_subject(&self.1) }
    }


}

// Validate the original tuple, not a truncated or normalized display string.
// Typical mailboxes need no temporary heap allocation for the shared UTF-16 grammar.
fn valid_mailbox(email: &[u8]) -> bool {
    use mail_backend::mailbox::{parse, Config};
    let Ok(text) = std::str::from_utf8(email) else { return false };
    if text.contains(|c: char| (c.is_control() && c != '\t') || matches!(c, '\u{2028}' | '\u{2029}')) { return false; }
    let mut short = [0u16; 128];
    let long;
    let units: &[u16] = if text.len() <= short.len() {
        let mut n = 0;
        for unit in text.encode_utf16() { short[n] = unit; n += 1; }
        &short[..n]
    } else {
        long = text.encode_utf16().collect::<Vec<_>>();
        &long
    };
    parse(units, Config::RELAXED, |_, _, _| ()).is_ok()
}

fn spoof_name(name: &str) -> bool {
    name.as_bytes().windows(2).any(|w| w[1] == b'@' && w[0] != b'(')
}

pub(crate) fn show_name(name: &str, address: &str) -> bool {
    !name.eq_ignore_ascii_case(address) && !spoof_name(name)
}

pub(super) fn typed_author(email: &[u8], label: &[u8]) -> Option<crate::reader_envelope::Participant> {
    if email.len() > 4096 || label.len() > 4096 || !email.is_ascii() || !valid_mailbox(email) { return None; }
    let name = std::str::from_utf8(label).ok()?;
    if name.contains(|c: char| c.is_control() || matches!(c, '\u{2028}' | '\u{2029}')) { return None; }
    // In particular, preserve all source whitespace inside a quoted local part.
    let address = std::str::from_utf8(email).ok()?;
    Some(crate::reader_envelope::Participant {
        name: if show_name(name, address) { name.to_owned() } else { String::new() },
        address: address.to_owned(),
    })
}

// Address.pack records one mailbox per tuple. An embedded comma or angle pair is
// not an address-list delimiter. Unsupported tuples remain passive source text.
fn first_packed(group: &[u8]) -> &[u8] {
    mail_backend::message_domain::packed_address::records(group).next().unwrap_or_default()
}

fn packed_tuple(pair: &[u8]) -> (&[u8], &[u8]) {
    let (address, name) = mail_backend::message_domain::packed_address::fields(pair);
    (address, name.unwrap_or_default())
}

pub(super) fn typed_first_packed(group: &[u8]) -> Option<crate::reader_envelope::Participant> {
    let (email, name) = packed_tuple(first_packed(group));
    typed_author(email, name)
}

pub(super) fn packed_participant(pair: &[u8]) -> (String, String) {
    let (email, name) = packed_tuple(pair);
    if email.contains(&b'\t') || !valid_mailbox(email) { return (list_title(pair), String::new()); }
    let address = list_title(email);
    let name = list_title(name);
    let name = if show_name(&name, &address) { name } else { String::new() };
    (name, address)
}

impl RowMeta {
    pub(super) fn from_source(
        mirror: bool,
        sender: &[u8],
        preview: &[u8],
        timestamp_ms: Option<i64>,
        read: Option<bool>,
        starred: Option<bool>,
    ) -> Self {
        let (mut sender, address) = if sender.is_empty() || sender.contains(&0) {
            (String::new(), String::new())
        } else if mirror {
            // An old mirror flattened encoded words before retaining From; a display
            // name can contain the same punctuation as multiple apparent mailboxes.
            (list_title(sender), String::new())
        } else {
            packed_participant(first_packed(sender))
        };
        if sender.is_empty() { sender.clone_from(&address); }
        let preview = list_title(preview);
        Self { sender, address, timestamp_ms, read, starred, preview, ..Self::default() }
    }
}

#[cfg(test)]
mod tests {
    use super::*;








    #[test]
    fn packed_first_sender_and_text_preview() {
        let meta = RowMeta::from_source(false,
            b"\"one,two\"@example.org;\x01Team, \"East\";\r\nOffice,\x01other@example.org;\x01Other",
            "One\u{2028}line".as_bytes(),
            Some(0),
            Some(false),
            Some(true),
        );
        assert_eq!(meta.sender, "Team, \"East\"; Office");
        assert_eq!(meta.address, "\"one,two\"@example.org");
        assert_eq!(meta.preview, "One line");
        assert_eq!((meta.timestamp_ms, meta.read, meta.starred), (Some(0), Some(false), Some(true)));
    }

    #[test]
    fn mirror_names_preserve_the_whole_source_without_claiming_an_address() {
        for from in [
            r#""Doe, A" <"one,two"@example.org>, b@example.org"#,
            "Support <first@example.org>, Named <author@example.org>",
            "Single <single@example.org>",
            "a@example.org",
        ] {
            let meta = RowMeta::from_source(true, from.as_bytes(), b"", None, None, None);
            assert_eq!(meta.sender, from);
            assert!(meta.address.is_empty());
        }
    }

    #[test]
    fn incomplete_or_nonpacked_table_text_never_invents_a_first_sender() {
        for data in [b"name <first@example.org>, other@example.org".as_slice(), b"apparent@example.org\0hidden"] {
            assert!(RowMeta::from_source(false, data, b"", None,None,None).address.is_empty());
        }
    }

    #[test]
    fn bare_or_spoofing_name_uses_actual_address() {
        for from in [
            b"a@example.org,\x01other@example.org;\x01Other".as_slice(),
            b"a@example.org;\x01wrong@example.org",
        ] {
            let meta = RowMeta::from_source(false, from, b"", None, None, None);
            assert_eq!(meta.sender, "a@example.org");
            assert_eq!(meta.address, meta.sender);
        }
    }
}
