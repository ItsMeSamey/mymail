//! The stock header viewer renders each raw field in original order, including duplicates.
use mail_backend::mime_structure::{invalid_header_char, MAX_HEADERS};

fn unsafe_text(c: char) -> bool {
    invalid_header_char(c) || matches!(c, '\u{061c}' | '\u{200e}' | '\u{200f}' |
        '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}')
}

fn append_value(output: &mut String, value: &str) -> Option<()> {
    if !value.contains("=?") { output.push_str(value); return Some(()); }
    let decoded = crate::flowed::decode_header_value(value)?;
    if decoded.chars().any(unsafe_text) { return None; }
    output.push_str(&decoded);
    Some(())
}

pub(crate) fn display(bytes: &[u8], stored: bool) -> Option<String> {
    if stored && bytes.len() > MAX_HEADERS { return None; }
    let mut lines = bytes[..bytes.len().min(MAX_HEADERS)].split_inclusive(|&b| b == b'\n');
    let mut output = String::new();
    let mut value = String::new();
    let mut have_field = false;
    let mut terminated = false;
    for line in &mut lines {
        let line = match line.strip_suffix(b"\n") {
            Some(content) => content.strip_suffix(b"\r").unwrap_or(content),
            None if stored => line,
            None => return None,
        };
        if line.is_empty() {
            terminated = true;
            break;
        }
        let line = std::str::from_utf8(line).ok()?;
        if line.chars().any(unsafe_text) { return None; }
        if line.starts_with([' ', '\t']) {
            if !have_field { return None; }
            value.push_str(line);
        } else {
            let (name, first) = line.split_once(':')?;
            if name.is_empty() || !name.bytes().all(|b| b.is_ascii_graphic()) { return None; }
            if have_field {
                append_value(&mut output, value.trim())?;
                output.push_str("\n\n");
                value.clear();
            }
            have_field = true;
            output.push_str(name);
            output.push_str(": ");
            value.push_str(first);
        }
    }
    if !stored && !terminated || stored && terminated && lines.next().is_some() { return None; }
    if have_field { append_value(&mut output, value.trim())?; }
    Some(output)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ordered_fields_preserve_case_duplicates_empty_values_and_fold_spacing() {
        let raw = b"Received:  first  \r\n\t  second \t\r\nX: \t\r\nrEcEiVeD: third";
        let expected = "Received: first  \t  second\n\nX: \n\nrEcEiVeD: third";
        assert_eq!(display(raw, true).as_deref(), Some(expected));
        assert_eq!(display(raw, false), None);
        let mut wire = raw.to_vec();
        wire.extend_from_slice(b"\r\n\r\n\xff\x00BODY");
        assert_eq!(display(&wire, false).as_deref(), Some(expected));
        assert_eq!(display(&wire, true), None);
        assert_eq!(display(b"", true), Some(String::new()));
        assert_eq!(display(b"", false), None);
        assert_eq!(display(b"\r\nsubject-like body", false), Some(String::new()));
    }

    #[test]
    fn words_use_the_existing_charset_decoder_and_never_inject_display_lines() {
        let raw = b"From: (=?ISO-8859-1?Q?Andr=E9?=)\t<x@y>\nSubject: =?UTF-8?Q?caf=C3?= \r\n\t=?UTF-8?Q?=A9?=\r\n";
        assert_eq!(display(raw, true).as_deref(), Some("From: (André)\t<x@y>\n\nSubject: café"));
        assert_eq!(display(b"X: =?UTF-8?Q?=C3?==?UTF-8?Q?=A9?=", true).as_deref(), Some("X: é"));
        // Android DecoderUtilTest splits one supplementary scalar across differently cased B words.
        assert_eq!(display(b"X: =?utf-8?B?b2hhaSDw?=\t=?UTF-8?b?n5Kp?=", true).as_deref(), Some("X: ohai 💩"));
        let literals = b"First: literal =?\nX: a=?us-ascii?Q?ok?=(=?UTF-8?X?bad?=) =?\nY: =?windows-1252?Q?=80?=";
        assert_eq!(display(literals, true).as_deref(), Some("First: literal =?\n\nX: aok(=?UTF-8?X?bad?=) =?\n\nY: €"));
        for value in ["=?UTF-8?Q?=0ABcc:_X?=", "=?UTF-8?Q?=E2=80=A8?=", "=?x-unknown?Q?text?=",
            "=?UTF-8?Q?bad=XY?=", "=?UTF-8?B?/w==?="] {
            assert!(display(format!("X: {value}\r\n").as_bytes(), true).is_none(), "{value}");
        }
    }

    #[test]
    fn undefined_windows_octets_can_be_shown_but_never_supply_a_forward_subject() {
        for (label, octet) in [("windows-1251", "98"), ("cp1251", "98"), ("windows-1252", "81"),
            ("cp1252", "9D"), ("windows-1255", "CA"), ("windows-1250", "81"), ("cP1255", "CA")] {
            let word = format!("=?{label}?Q?A={octet}B?=");
            assert_eq!(display(format!("Subject: {word}").as_bytes(), true).as_deref(), Some("Subject: A�B"));
            assert!(crate::sync::forward_subject(word).is_none());
        }
    }

    #[test]
    fn windows_subject_aliases_preserve_the_valid_original_for_display_and_forward() {
        for (label, wire, expected) in [("cP1251", "=CF=F0=E8=E2=E5=F2", "Привет"), ("CP1252", "=80", "€")] {
            let word = format!("=?{label}?Q?{wire}?=");
            assert_eq!(display(format!("Subject: {word}").as_bytes(), true), Some(format!("Subject: {expected}")));
            assert_eq!(crate::sync::forward_subject(word).as_deref(), Some(expected));
        }
    }

    #[test]
    fn utf16_headers_use_the_declared_byte_order_and_group_before_decoding() {
        for (word, expected) in [
            ("=?UTF-16?B?AEE=?=", "A"),            // no BOM: big endian
            ("=?UTF-16?B?//5BAA==?=", "A"),        // little-endian BOM
            ("=?UTF-16BE?B?/v8AQQ==?=", "\u{feff}A"),
            ("=?UTF-16LE?B?//5BAA==?=", "\u{feff}A"),
            ("=?UTF-16BE?B?2D0=?=\r\n\t=?utf-16be?b?3Iw=?=", "💌"),
            ("=?UTF-16?Q?=00A=00?=", "A\u{fffd}"),
            ("=?UTF-16?B?AA==?=", "\u{fffd}"),
        ] {
            assert_eq!(display(format!("X: {word}").as_bytes(), true), Some(format!("X: {expected}")));
        }
        for word in ["=?UTF-16LE?B?/v8AQQ==?=", "=?UTF-16BE?B?2D0=?=",
            "=?UTF-16BE?B?AAo=?="] {
            assert_eq!(display(format!("X: {word}").as_bytes(), true), None);
        }
    }

    #[test]
    fn header_boundary_is_bounded_independently_of_wire_body() {
        let mut wire = b"X:".to_vec();
        wire.resize(MAX_HEADERS - 4, b'x');
        wire.extend_from_slice(b"\r\n\r\n");
        assert_eq!(display(&wire, true).unwrap().len(), MAX_HEADERS - 3);
        wire.extend_from_slice(b"Secret body");
        assert!(display(&wire, false).is_some());
        wire.insert(2, b'x');
        assert!(display(&wire, false).is_none());
        for invalid in [b"\tcontinuation\n".as_slice(), b"X : invalid\n", b"bad\n",
            b"X: bad\rfold\n", b"X: \xff\n", b"X: ok\r"] {
            assert!(display(invalid, true).is_none());
        }
    }
}
