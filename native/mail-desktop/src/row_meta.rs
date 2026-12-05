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

// Mirrors retain an unfolded From header, not Android's packed list. Locate
// the first mailbox without splitting a quoted name/local part or angle pair.
// Unsupported syntax stays a source label instead of guessing a correspondent.
fn first_mailbox(value: &[u8]) -> Option<(&[u8], &[u8])> {
    let mut first = value.trim_ascii();
    if first.is_empty() { return None; }
    let (mut open, mut close, mut quoted, mut escaped) = (None, None, false, false);
    for (i, &b) in first.iter().enumerate() {
        match b {
            _ if escaped => escaped = false,
            b'\\' if quoted => escaped = true,
            b'"' => quoted = !quoted,
            _ if quoted => (),
            b'<' if open.is_none() => open = Some(i),
            b'>' if open.is_some() && close.is_none() => close = Some(i),
            b',' if open.is_none() || close.is_some() => {
                first = first[..i].trim_ascii_end();
                break;
            }
            b'<' | b'>' | b'(' | b')' | b':' | b';' => return None,
            _ => (),
        }
    }
    if quoted { return None; }
    let (email, name) = match (open, close) {
        (Some(i), Some(j)) if j + 1 == first.len() => (first[i + 1..j].trim_ascii(), first[..i].trim_ascii()),
        (None, None) => (first, &[][..]),
        _ => return None,
    };
    use mail_backend::mailbox::{parse, Config};
    let wire: Vec<_> = std::str::from_utf8(email).ok()?.encode_utf16().collect();
    parse(&wire, Config::RELAXED, |_, _, _| (email, name)).ok()
}

fn mirror_sender(value: &[u8]) -> (String, String) {
    let Some((email, name)) = first_mailbox(value) else {
        return (String::new(), list_title(value));
    };
    let name = match name.strip_prefix(b"\"").and_then(|s| s.strip_suffix(b"\"")) {
        Some(raw) if raw.contains(&b'\\') => {
            let mut it = raw.iter().copied();
            let name: Vec<_> = std::iter::from_fn(|| match it.next()? {
                b'\\' => it.next(),
                b => Some(b),
            }).collect();
            list_title(&name)
        }
        Some(raw) => list_title(raw),
        None => list_title(name),
    };
    (list_title(email), name)
}

impl RowMeta {
    pub(super) fn from_columns(
        sender: &[u8],
        preview: &[u8],
        preview_type: &[u8],
        timestamp_ms: Option<i64>,
        read: Option<bool>,
        starred: Option<bool>,
    ) -> Self {
        // Address.pack uses two-byte delimiters, not RFC 5322 list syntax.
        // Punctuation not followed by SOH is part of the address or name.
        let first = sender
            .windows(2)
            .position(|w| w == b",\x01")
            .map_or(sender, |i| &sender[..i]);
        let (address, mut sender) = match first.windows(2).position(|w| w == b";\x01") {
            Some(i) => (list_title(&first[..i]), list_title(&first[i + 2..])),
            None if first.len() == sender.len() => mirror_sender(first),
            None => (list_title(first), String::new()),
        };
        // Match Android's friendly-name policy: a name impersonating another
        // mailbox must not hide the actual From address.
        if !address.is_empty() && (sender.is_empty() || sender.as_bytes().windows(2).any(|w| w[1] == b'@' && w[0] != b'(')) {
            sender.clone_from(&address);
        }
        let preview = if preview_type == b"text" { list_title(preview) } else { String::new() };
        Self { sender, address, timestamp_ms, read, starred, preview }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn packed_first_sender_and_text_preview() {
        let meta = RowMeta::from_columns(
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
    fn mirror_accepts_single_angle_mailbox() {
        let meta = RowMeta::from_columns(
            br#""Doe, \"E\" <sales>" <"team>"@example.org>"#, b"", b"", None, None, None,
        );
        assert_eq!(meta.sender, r#"Doe, "E" <sales>"#);
        assert_eq!(meta.address, r#""team>"@example.org"#);
    }

    #[test]
    fn mirror_projects_first_author_not_the_whole_list() {
        for (from, sender, address) in [
            ("Alice <a@example.org>, Bob <b@example.org>", "Alice", "a@example.org"),
            (r#""Doe, A" <"one,two"@example.org>, b@example.org"#, "Doe, A", r#""one,two"@example.org"#),
            ("a@example.org, b@example.org", "a@example.org", "a@example.org"),
        ] {
            let meta = RowMeta::from_columns(from.as_bytes(), b"", b"", None, None, None);
            assert_eq!((meta.sender.as_str(), meta.address.as_str()), (sender, address));
        }
    }

    #[test]
    fn ambiguous_mirror_preserves_source_without_assigning_a_mailbox() {
        for from in [
            "Doe, Jane <a@example.org>",
            "Alice <not an address>, Bob <b@example.org>",
            "Alice <a@example.org> suffix <b@example.org>",
            "Alice (\"Sales, Team\" <wrong@example.org>) <a@example.org>",
        ] {
            let meta = RowMeta::from_columns(from.as_bytes(), b"", b"", None, None, None);
            assert_eq!(meta.sender, from);
            assert!(meta.address.is_empty());
        }
    }

    #[test]
    fn bare_or_spoofing_name_uses_actual_address() {
        for from in [
            b"a@example.org,\x01other@example.org;\x01Other".as_slice(),
            b"a@example.org;\x01wrong@example.org",
        ] {
            let meta = RowMeta::from_columns(from, b"", b"none", None, None, None);
            assert_eq!(meta.sender, "a@example.org");
            assert_eq!(meta.address, meta.sender);
        }
    }

    #[test]
    fn non_text_types_never_expose_stale_previews() {
        for kind in [b"none".as_slice(), b"encrypted", b"error", b"unknown", b""] {
            assert_eq!(RowMeta::from_columns(b"", b"stale", kind, None, None, None), RowMeta::default());
        }
    }
}
