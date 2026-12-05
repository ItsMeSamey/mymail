//! Presentation fields from the account database. Dates stay in epoch
//! milliseconds; each host formats them in its own locale and time zone.
use super::list_title;

#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct RowMeta {
    pub sender: String,
    pub address: String,
    pub timestamp_ms: Option<i64>,
    pub read: Option<bool>,
    pub starred: Option<bool>,
    pub preview: String,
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

fn show_name(name: &str, address: &str) -> bool {
    !name.eq_ignore_ascii_case(address) && !name.as_bytes().windows(2).any(|w| w[1] == b'@' && w[0] != b'(')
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
pub(super) fn packed_participant(pair: &[u8]) -> (String, String) {
    let (email, name) = pair.windows(2).position(|w| w == b";\x01")
        .map_or((pair, &[][..]), |i| (&pair[..i], &pair[i + 2..]));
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
        preview_type: &[u8],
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
            let first = sender.windows(2).position(|w| w == b",\x01").map_or(sender, |i| &sender[..i]);
            packed_participant(first)
        };
        if sender.is_empty() { sender.clone_from(&address); }
        let preview = if preview_type == b"text" { list_title(preview) } else { String::new() };
        Self { sender, address, timestamp_ms, read, starred, preview }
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
            b"text",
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
            let meta = RowMeta::from_source(true, from.as_bytes(), b"", b"", None, None, None);
            assert_eq!(meta.sender, from);
            assert!(meta.address.is_empty());
        }
    }

    #[test]
    fn incomplete_or_nonpacked_table_text_never_invents_a_first_sender() {
        for data in [b"name <first@example.org>, other@example.org".as_slice(), b"apparent@example.org\0hidden"] {
            assert!(RowMeta::from_source(false, data, b"", b"", None,None,None).address.is_empty());
        }
    }

    #[test]
    fn bare_or_spoofing_name_uses_actual_address() {
        for from in [
            b"a@example.org,\x01other@example.org;\x01Other".as_slice(),
            b"a@example.org;\x01wrong@example.org",
        ] {
            let meta = RowMeta::from_source(false, from, b"", b"none", None, None, None);
            assert_eq!(meta.sender, "a@example.org");
            assert_eq!(meta.address, meta.sender);
        }
    }

    #[test]
    fn non_text_types_never_expose_stale_previews() {
        for kind in [b"none".as_slice(), b"encrypted", b"error", b"unknown", b""] {
            assert_eq!(RowMeta::from_source(false, b"", b"stale", kind, None, None, None), RowMeta::default());
        }
    }
}
