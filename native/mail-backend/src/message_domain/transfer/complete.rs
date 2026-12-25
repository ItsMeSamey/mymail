//! Whole MIME transfers. Do not use these profiles for Android's streaming
//! display recovery or its URL-safe, noise-tolerant encoded-word Base64 path.
use alloc::{borrow::Cow, vec::Vec};
use crate::mime_decode::hex;
use super::{append, DecodeError};

#[derive(Clone, Copy, Eq, PartialEq)]
pub enum Base64Padding {
    /// Complete MIME parts and strict encoded words also require zero pad bits.
    Canonical,
    /// Wire import and forwarding require full quartets, including any padding.
    Required,
    /// A stored body can lack padding, but cannot supply only part of it.
    Optional,
}

pub fn base64(raw: &[u8], padding: Base64Padding, limit: usize) -> Result<Vec<u8>, DecodeError> {
    use ::base64::{alphabet, engine::{general_purpose::{GeneralPurpose, NO_PAD, PAD, STANDARD}}, Engine};
    const WIRE: GeneralPurpose = GeneralPurpose::new(&alphabet::STANDARD, PAD.with_decode_allow_trailing_bits(true));
    const STORED: GeneralPurpose = GeneralPurpose::new(&alphabet::STANDARD, NO_PAD.with_decode_allow_trailing_bits(true));
    // Strip MIME whitespace in bounded batches. A padded batch must be the
    // final one, even if another valid quartet follows after a line break.
    let mut symbols = raw.iter().copied().filter(|&b| !matches!(b, b' ' | b'\t' | b'\r' | b'\n')).peekable();
    let mut out = Vec::new();
    let mut encoded = [0; 4096];
    let mut decoded = [0; 3072];
    while symbols.peek().is_some() {
        let capacity = ((limit - out.len()) / 3).min(1023) * 4 + 4;
        let mut len = 0;
        for byte in symbols.by_ref().take(capacity) {
            encoded[len] = byte;
            len += 1;
        }
        let chunk = &encoded[..len];
        let engine = match padding {
            Base64Padding::Canonical => &STANDARD,
            Base64Padding::Optional if !chunk.ends_with(b"=") => &STORED,
            _ => &WIRE,
        };
        let n = engine.decode_slice(chunk, &mut decoded).map_err(|_| DecodeError::Invalid)?;
        append(&mut out, &decoded[..n], limit)?;
        if chunk.ends_with(b"=") && symbols.peek().is_some() { return Err(DecodeError::Invalid); }
    }
    Ok(out)
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum QuotedMode {
    StoredBody,
    WireBody,
    HeaderWord,
}

pub fn quoted_printable(bytes: &[u8], mode: QuotedMode) -> Option<Cow<'_, [u8]>> {
    if mode == QuotedMode::HeaderWord {
        let Some(first) = bytes.iter().position(|&b| matches!(b, b'=' | b'_')) else {
            return Some(Cow::Borrowed(bytes));
        };
        let mut out = Vec::with_capacity(bytes.len());
        out.extend_from_slice(&bytes[..first]);
        crate::mime_decode::quoted(&bytes[first..], &mut out, false)?;
        return Some(Cow::Owned(out));
    }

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
        let first = text.iter().position(|&b| b == b'=');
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
            let soft = before_lf.is_some() && text.ends_with(b"=");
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
                buffer.push(b);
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

#[cfg(test)]
mod tests {
    use super::*;
    use Base64Padding::*;
    use DecodeError::*;
    use QuotedMode::*;

    #[test]
    fn complete_quartets_distinguish_padding_from_canonical_pad_bits() {
        for (wire, expected) in [(b"YR==", &b"a"[..]), (b"YWJ=", &b"ab"[..])] {
            assert_eq!(base64(wire, Canonical, 3), Err(Invalid));
            for profile in [Required, Optional] {
                assert_eq!(base64(wire, profile, 3).unwrap(), expected);
            }
        }
        for profile in [Canonical, Required, Optional] {
            for broken in [b"YQ=".as_slice(), b"=", b"YQ==A", b"YQ=H", b"YWJjZ", b"Y?Q=="] {
                assert_eq!(base64(broken, profile, 8), Err(Invalid));
            }
            assert_eq!(base64(b"Y Q\t=\r\n=", profile, 1).unwrap(), b"a");
            assert_eq!(base64(b"YWJj?", profile, 2), Err(TooLarge));
        }
        assert_eq!(base64(b"YWJjZ A", Required, 4), Err(Invalid));
        assert_eq!(base64(b"YWJjZ A", Optional, 4).unwrap(), b"abcd");
        assert_eq!(base64(b"YWJjZ A", Optional, 3), Err(TooLarge));
    }

    #[test]
    fn batch_boundaries_do_not_restart_a_padded_part() {
        let prefix = "YWJj\r\n".repeat(1023);
        let padded = prefix + "YQ==";
        let decoded = base64(padded.as_bytes(), Canonical, 3072).unwrap();
        assert_eq!(decoded.len(), 3070);
        assert!(decoded.ends_with(b"abca"));
        assert_eq!(base64((padded + "\nYQ==").as_bytes(), Optional, 3073), Err(Invalid));
    }

    #[test]
    fn header_escapes_do_not_inherit_body_or_display_recovery() {
        assert!(matches!(quoted_printable(b"plain", HeaderWord), Some(Cow::Borrowed(_))));
        assert_eq!(quoted_printable(b"a_=5F=FF", HeaderWord).unwrap().as_ref(), b"a _\xff");
        assert_eq!(quoted_printable(b"a_=\r\nb", WireBody).unwrap().as_ref(), b"a_b");
        assert!(quoted_printable(b"a_=\r\nb", HeaderWord).is_none());
        assert_eq!(quoted_printable(b"x=Z_ \t", StoredBody).unwrap().as_ref(), b"x=Z_");
        assert!(quoted_printable(b"x=Z_ \t", WireBody).is_none());
        assert_eq!(quoted_printable(b"_\xff ", HeaderWord).unwrap().as_ref(), b" \xff ");
        let mut out = Vec::new();
        assert_eq!(crate::mime_decode::quoted(&[95u16, 61, 52, 49], &mut out, true), Some(()));
        assert_eq!(out, b" A");
        for ch in [0u16, 32, 127, 0xff, 0x141, 0xd800] {
            assert_eq!(crate::mime_decode::quoted(&[ch], &mut out, true), None);
            assert_eq!(crate::mime_decode::quoted(&[61, ch, 48], &mut out, true), None);
        }
    }
}
