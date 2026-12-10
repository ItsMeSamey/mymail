//! Decode a stored MIME body before passing its text to the reader.
//! The caller bounds the selected part; no file or network access happens here.
use mail_backend::message_domain::charset::decode_cached;
pub(crate) use mail_backend::message_domain::charset::{
    declared_body_encoding, declared_encoding, html_charset, is_mail_display_codec,
    legacy_display_encoding, strict_euc_jp, strict_euc_kr, strict_iso2022_jp, strict_utf16,
    LegacyCharset, Utf32,
};
use std::borrow::Cow;

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
pub enum DecodeError {
    TransferEncoding,
    InvalidBase64,
    Charset,
}

impl std::fmt::Display for DecodeError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(match self {
            Self::TransferEncoding => "Unsupported message transfer encoding.",
            Self::InvalidBase64 => "Incomplete or invalid Base64 message body.",
            Self::Charset => "Unsupported message character encoding.",
        })
    }
}

#[cfg(test)]
fn decode(encoding: &str, charset: &str, bytes: &[u8]) -> Result<String, DecodeError> {
    decode_input(encoding, charset, false, Cow::Borrowed(bytes))
}

pub fn decode_owned(encoding: &str, charset: &str, html: bool, bytes: Vec<u8>) -> Result<String, DecodeError> {
    decode_input(encoding, charset, html, Cow::Owned(bytes))
}

fn decode_input(
    encoding: &str,
    charset: &str,
    html: bool,
    bytes: Cow<'_, [u8]>,
) -> Result<String, DecodeError> {
    let body = transfer(encoding, bytes)?;
    decode_cached(charset, html, body).ok_or(DecodeError::Charset)
}

pub(crate) fn transfer<'a>(encoding: &str, bytes: Cow<'a, [u8]>) -> Result<Cow<'a, [u8]>, DecodeError> {
    let encoding = encoding.trim();
    Ok(if encoding.is_empty()
        || ["7bit", "8bit", "binary"].iter().any(|s| encoding.eq_ignore_ascii_case(s))
    {
        bytes
    } else if encoding.eq_ignore_ascii_case("quoted-printable") {
        let decoded = quoted_printable(&bytes, QuotedMode::StoredBody)
            .expect("stored bodies accept malformed escapes");
        match decoded {
            Cow::Borrowed(_) => bytes,
            Cow::Owned(decoded) => Cow::Owned(decoded),
        }
    } else if encoding.eq_ignore_ascii_case("base64") {
        Cow::Owned(base64(&bytes, Base64Padding::Optional)?)
    } else {
        return Err(DecodeError::TransferEncoding);
    })
}

fn hex(byte: u8) -> Option<u8> {
    match byte {
        b'0'..=b'9' => Some(byte - b'0'),
        b'A'..=b'F' | b'a'..=b'f' => Some((byte | 32) - b'a' + 10),
        _ => None,
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum QuotedMode {
    StoredBody,
    WireBody,
    HeaderWord,
}

pub(crate) fn quoted_printable(bytes: &[u8], mode: QuotedMode) -> Option<Cow<'_, [u8]>> {
    let mut out = None;
    let mut offset = 0;
    for line in bytes.split_inclusive(|&b| b == b'\n') {
        let before_lf = line.strip_suffix(b"\n");
        let raw = match before_lf {
            Some(l) => l.strip_suffix(b"\r").unwrap_or(l),
            None => line,
        };
        // The cached reader drops transport padding before testing for a soft
        // break. Import preserves physical whitespace and rejects bad escapes.
        let text = if mode == QuotedMode::StoredBody {
            let end = raw.iter().rposition(|b| !matches!(b, b' ' | b'\t')).map_or(0, |i| i + 1);
            &raw[..end]
        } else {
            raw
        };
        let first = text.iter()
            .position(|&b| b == b'=' || (mode == QuotedMode::HeaderWord && b == b'_'));
        if text.len() == raw.len() && first.is_none() {
            if let Some(buffer) = out.as_mut() {
                Vec::extend_from_slice(buffer, line);
            }
        } else {
            let buffer = out.get_or_insert_with(|| {
                let mut vec = Vec::with_capacity(bytes.len());
                vec.extend_from_slice(&bytes[..offset]);
                vec
            });
            let soft = mode != QuotedMode::HeaderWord && before_lf.is_some() && text.ends_with(b"=");
            let text = if soft { &text[..text.len() - 1] } else { text };
            let first = first.unwrap_or(text.len()).min(text.len());
            buffer.extend_from_slice(&text[..first]);
            let mut tail = &text[first..];
            while let Some((&b, next)) = tail.split_first() {
                if b == b'=' {
                    if let [high, low, rest @ ..] = next {
                        if let (Some(high), Some(low)) = (hex(*high), hex(*low)) {
                            buffer.push(high << 4 | low);
                            tail = rest;
                            continue;
                        }
                    }
                    if mode != QuotedMode::StoredBody {
                        return None;
                    }
                }
                buffer.push(if mode == QuotedMode::HeaderWord && b == b'_' { b' ' } else { b });
                tail = next;
            }
            if !soft {
                buffer.extend_from_slice(&line[raw.len()..]);
            }
        }
        offset += line.len();
    }
    Some(out.map_or(Cow::Borrowed(bytes), Cow::Owned))
}

pub(crate) enum Base64Padding { Required, Optional }

pub(crate) fn base64(bytes: &[u8], padding: Base64Padding) -> Result<Vec<u8>, DecodeError> {
    let mut out = Vec::with_capacity(bytes.len() - bytes.len().div_ceil(4));
    let (mut bits, mut count, mut pads) = (0u16, 0u8, 0u8);
    for &b in bytes {
        let value = match b {
            b'A'..=b'Z' => b - b'A',
            b'a'..=b'z' => b - b'a' + 26,
            b'0'..=b'9' => b - b'0' + 52,
            b'+' => 62,
            b'/' => 63,
            b' ' | b'\t' | b'\r' | b'\n' => continue,
            b'=' if pads < 2 => { pads += 1; continue; }
            _ => return Err(DecodeError::InvalidBase64),
        };
        if pads != 0 { return Err(DecodeError::InvalidBase64); }
        bits = (bits << 6) | u16::from(value);
        count += 6;
        if count >= 8 {
            count -= 8;
            out.push((bits >> count) as u8);
        }
    }
    // Stored bodies may omit padding. Any supplied padding must finish the final quartet.
    if count == 6 || ((pads != 0 || matches!(padding, Base64Padding::Required)) && pads * 2 != count) {
        return Err(DecodeError::InvalidBase64);
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn declared_utf32_only_admits_complete_scalars_in_the_selected_order() {
        let scalars = ['A', '界', '💙', '\u{feff}', '\u{10ffff}'];
        let expected: String = scalars.iter().collect();
        for (le, tag, mark) in [(true, "UTF-32LE", [0xff,0xfe,0,0]), (false, "utf-32be", [0,0,0xfe,0xff])] {
            let bytes: Vec<_> = scalars.iter().flat_map(|&c|
                if le { (c as u32).to_le_bytes() } else { (c as u32).to_be_bytes() }).collect();
            assert_eq!(decode("binary", tag, &bytes).unwrap(), expected);
            if !le { assert_eq!(decode("binary", "utf-32", &bytes).unwrap(), expected); }
            let marked = [&mark[..], &bytes].concat();
            assert_eq!(decode("binary", "Utf-32", &marked).unwrap(), expected);
            assert_eq!(decode("binary", tag, &marked), Err(DecodeError::Charset));
            for len in 1..4 {
                assert_eq!(decode("binary", tag, &bytes[..bytes.len()-len]), Err(DecodeError::Charset));
            }
        }
        for invalid in [0xd800u32, 0xdfff, 0x110000, u32::MAX] {
            assert_eq!(decode("8bit", "utf-32", &invalid.to_be_bytes()), Err(DecodeError::Charset));
            assert_eq!(decode("8bit", "utf-32le", &invalid.to_le_bytes()), Err(DecodeError::Charset));
        }
    }
    #[test]
    fn normal_identity_encodings_pass_text_unchanged() {
        for tag in ["", "7BIT", " 8bit ", "BiNaRy"] {
            assert_eq!(decode(tag, "UTF-8", "Grüße\r\n".as_bytes()).unwrap(), "Grüße\r\n");
        }
        assert_eq!(decode("x-uuencode", "", b""), Err(DecodeError::TransferEncoding));
    }
    #[test]
    fn windows_mail_preserves_combining_marks_and_distinguishes_repair_from_import() {
        for (label, bytes, expected) in [
            ("WINDOWS-1255", b"A\xcaB".as_slice(), "A�B"),
            ("windows-1257", b"\x9f", "�"),
            ("windows-1258", b"e\xf2", "e\u{0323}"),
            ("windows-1254", b"\x80", "€"),
            ("ISO-8859-9", b"\x80", "\u{80}"), ("Latin5", b"\x80\xdd", "\u{80}İ"),
            ("l5", b"\x91", "\u{91}"), ("LATIN2", b"\xa1", "Ą"), ("L2", b"\xb1", "ą"),
        ] {
            assert_eq!(decode("8bit", label, bytes).as_deref(), Ok(expected));
            let codec = legacy_display_encoding(label).unwrap();
            assert_eq!(codec.decode(bytes).as_deref(), (!expected.contains('�')).then_some(expected));
        }
        assert!(legacy_display_encoding("tis-620").is_none()); // Not a synonym for Windows-874 in Mail.
    }

    #[test]
    fn owned_utf8_keeps_the_storage_allocation() {
        for (tag, charset, body) in [
            ("8bit", "UTF-8", "Grüße"),
            ("7bit", "us-ascii", "plain text"),
            ("binary", "", "¡Hola!"),
            ("quoted-printable", "", "ordinary unescaped bytes"),
        ] {
            let bytes = body.as_bytes().to_vec();
            let storage = bytes.as_ptr();
            let decoded = decode_owned(tag, charset, false, bytes).unwrap();
            assert_eq!(decoded, body);
            assert_eq!(decoded.as_ptr(), storage);
        }
    }
    #[test]
    fn owned_input_obeys_bom_stateful_and_invalid_encoding_rules() {
        // ISO-2022-JP can be valid as bytewise UTF-8 while containing non-ASCII text.
        for (encoding, charset, input, expected) in [
            ("7bit", "ISO-2022-JP", b"\x1b$B$\x22\x1b(B".as_slice(), "あ"),
            ("binary", "windows-1252", b"\xff\xfeh\0", "h"),
            ("binary", "UTF-8", b"\xef\xbb\xbfa", "a"),
            ("8bit", "UTF-8", b"a\xffb", "a�b"),
            ("8bit", "windows-1251", b"A\x98B", "A�B"),
            ("8bit", "CP1252", b"A\x80\x81\x8dB", "A€��B"),
            ("8bit", "latin1", b"A\x80\x81B", "A\u{80}\u{81}B"),
            ("8bit", "", b"a\x80b", "a€b"),
            ("base64", "Shift_JIS", b"gqA=", "あ"),
            ("quoted-printable", "", b"=C3=A9", "é"),
        ] {
            assert_eq!(decode_owned(encoding, charset, false, input.to_vec()).unwrap(), expected);
        }
        assert_eq!(decode_owned("binary", "bad-charset", false, vec![255]), Err(DecodeError::Charset));
    }
    #[test]
    fn html_hint_keeps_existing_bom_plain_and_unknown_charset_behavior() {
        let tag = b"<meta http-equiv=Content-Type content=\"text/html; charset=windows-1251\">";
        let tail = b"<p>\xd1\x82</p>"; // UTF-8 for Cyrillic т.
        let plain = [tag.as_slice(), tail.as_slice()].concat();
        assert_eq!(decode_owned("8bit", "", false, plain.clone()).unwrap(), std::str::from_utf8(&plain).unwrap());
        let bom = [b"\xef\xbb\xbf".as_slice(), plain.as_slice()].concat();
        assert_eq!(decode_owned("8bit", "", true, bom).unwrap(), std::str::from_utf8(&plain).unwrap());
        let unknown = "<meta http-equiv=Content-Type content=\"text/html; charset=unknown-codec\">т";
        assert_eq!(decode_owned("8bit", "", true, unknown.as_bytes().into()).unwrap(), unknown);
    }
    #[test]
    fn qp_body_handles_wrapping_and_keeps_underscores() {
        assert_eq!(decode("Quoted-Printable", "iso-8859-1",
            b"<p>caf=E9=_x=\r\n_y=3d=\n_z\r\nend==ZZ").unwrap(), "<p>café=_x_y=_z\r\nend==ZZ");
        for mode in [QuotedMode::StoredBody, QuotedMode::WireBody, QuotedMode::HeaderWord] {
            assert!(matches!(quoted_printable(b"plain-body", mode), Some(Cow::Borrowed(_))));
        }
    }
    #[test]
    fn qp_ignores_only_transport_padding() {
        let input = b"a \t\r\nb=20=09= \t\r\nc\nend\t";
        assert_eq!(decode("quoted-printable", "", input).unwrap(), "a\r\nb \tc\nend");
    }
    #[test]
    fn base64_handles_mime_whitespace_and_missing_padding() {
        for (b64, expected) in [("", ""), ("YQ==", "a"), ("YQ", "a"), ("YmM=", "bc"),
                              ("Y\tmM", "bc"), ("TWFu\r\nIE1hbg==", "Man Man")] {
            assert_eq!(decode("base64", "", b64.as_bytes()).unwrap(), expected);
        }
        for bad in ["=", "A", "AB=", "AAA==", "YQ==YQ==", "AAAA=", "AAAA!", "===="] {
            assert_eq!(decode("base64", "", bad.as_bytes()), Err(DecodeError::InvalidBase64));
        }
    }
    #[test]
    fn single_byte_aliases_require_the_same_mime_identity() {
        for n in [1250, 1253, 1254, 1255, 1256, 1257, 1258] {
            let cp = legacy_display_encoding(&format!("Cp{n}")).unwrap();
            assert!(Some(cp) == legacy_display_encoding(&format!("windows-{n}")));
        }
        let oem = legacy_display_encoding("IBM866").unwrap();
        for alias in ["866", "CP866", "csIBM866"] {
            assert!(Some(oem) == legacy_display_encoding(alias));
        }
        for other in ["cp874", "cp-1255", "cp8660", "866 ", "x-ibm866"] {
            assert!(legacy_display_encoding(other).is_none(), "{other}");
        }
        assert!(legacy_display_encoding("cp1254") != legacy_display_encoding("ISO-8859-9"));
    }

    #[test]
    fn charset_decoding_works_after_transfer_decoding() {
        assert_eq!(decode("base64", "Shift_JIS", b"gqA=").unwrap(), "あ");
        assert_eq!(decode("base64", "cp932", b"gqA=").unwrap(), "あ");
        assert_eq!(decode("8bit", "", "¡Hola!".as_bytes()).unwrap(), "¡Hola!");
        assert_eq!(decode("8bit", "us-ascii", b"\x93hello\x94").unwrap(), "“hello”");
        assert_eq!(decode("8bit", "X-no-such-encoding", b"hello").unwrap(), "hello");
        assert_eq!(decode("8bit", "X-no-such-encoding", b"\xff"), Err(DecodeError::Charset));
        assert_eq!(decode("8bit", "UTF-8", b"a\xffb").unwrap(), "a�b");
    }
    #[test]
    fn numbered_jis_fallback_requires_an_ascii_digit_suffix() {
        let jis = b"\x1b$B$\x22\x1b(B";
        assert_eq!(decode("7bit", " \"IsO-2022-Jp-00042\" ", jis).unwrap(), "あ");
        for label in ["iso-2022-jp-", "iso-2022-jp-4a", "iso-2022-jp-+42", "iso-2022-jp-４２",
                      "x-iso-2022-jp-42", "iso-2022-jp-42-0"] {
            assert_eq!(decode("7bit", label, jis).unwrap().as_bytes(), jis, "{label}");
            assert_eq!(decode("8bit", label, &[0xff]), Err(DecodeError::Charset), "{label}");
        }
    }

    #[test]
    fn unicode_bom_wins_over_wrong_or_missing_label() {
        assert_eq!(decode("binary","ISO-8859-1", b"\xff\xfeh\0i\0").unwrap(), "hi");
        assert_eq!(decode("binary","", b"\xfe\xff\0A").unwrap(), "A");
        assert_eq!(decode("8bit","windows-1252", b"\xef\xbb\xbfcaf\xc3\xa9").unwrap(), "café");
    }
}
