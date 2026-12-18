//! Bounded content-transfer decoding for complete MIME body bytes.

use alloc::vec::Vec;
use crate::mime_decode::hex;

pub mod complete;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DecodeError {
    Unsupported,
    Invalid,
    TooLarge,
}

/// Decode one body, without charset conversion. The limit is on decoded bytes;
/// skipped line breaks, padding, and soft wraps do not count against it.
pub fn decode(raw: &[u8], encoding: &str, max_bytes: usize) -> Result<Vec<u8>, DecodeError> {
    let encoding = encoding.trim_matches(|c: char| c.is_ascii_whitespace());
    if encoding.is_empty()
        || ["7bit", "8bit", "binary"].iter().any(|name| encoding.eq_ignore_ascii_case(name))
    {
        let mut out = Vec::new();
        append(&mut out, raw, max_bytes)?;
        Ok(out)
    } else if encoding.eq_ignore_ascii_case("base64") {
        complete::base64(raw, complete::Base64Padding::Canonical, max_bytes)
    } else if encoding.eq_ignore_ascii_case("quoted-printable") {
        quoted_printable(raw, max_bytes)
    } else {
        Err(DecodeError::Unsupported)
    }
}

/// Decode a stored body for display using the legacy mime4j SILENT policy.
/// Unknown encodings retain the original bytes. The decoded limit applies
/// after that policy, and exceeding it never returns a successful prefix.
pub fn decode_display(raw: &[u8], encoding: &str, max_decoded: usize) -> Result<Vec<u8>, DecodeError> {
    let mut out = Vec::new();
    let base64 = encoding.eq_ignore_ascii_case("base64");
    if base64 || encoding.eq_ignore_ascii_case("quoted-printable") {
        DisplayDecoder::default().feed(raw, base64, true, usize::MAX, &mut out, max_decoded)?;
    } else {
        append(&mut out, raw, max_decoded)?;
    }
    Ok(out)
}

fn append(out: &mut Vec<u8>, bytes: &[u8], limit: usize) -> Result<(), DecodeError> {
    if bytes.len() > limit - out.len() {
        return Err(DecodeError::TooLarge);
    }
    let needed = out.len() + bytes.len();
    if needed > out.capacity() {
        let capacity = needed.max(out.capacity().saturating_mul(2).max(32).min(limit));
        out.try_reserve_exact(capacity - out.len()).map_err(|_| DecodeError::TooLarge)?;
    }
    out.extend_from_slice(bytes);
    Ok(())
}

// Display routines adapted from Apache James mime4j Base64InputStream and
// QuotedPrintableInputStream (Apache License 2.0), using their SILENT monitor.
// Keep this separate from complete-message admission.
#[derive(Default)]
pub struct DisplayDecoder {
    // Base64 quantum, or QP second escape byte + phase. No pointer or handle.
    pub quantum: [i32; 3],
    pub blanks: Vec<u8>,
}

impl DisplayDecoder {
    pub fn finished(&self) -> bool { self.quantum[1] == -1 }

    // Preserve only enough undecided blanks to report output overflow on
    // a later flush. Newline and EOF discard even an oversized trailing run.
    fn hold(&mut self, bytes: &[u8], budget: usize, output_limit: usize) -> Result<(), DecodeError> {
        let count = bytes.len().min(output_limit.saturating_add(1).saturating_sub(self.blanks.len()));
        append(&mut self.blanks, &bytes[..count], budget)
    }

    /// Decode a fragment, appending to caller-owned storage. On failure
    /// discard the operation, including any partially written fragment.
    pub fn feed(&mut self, raw: &[u8], base64: bool, finish: bool, pending_limit: usize,
                out: &mut Vec<u8>, limit: usize) -> Result<(), DecodeError> {
        if out.len() > limit || self.blanks.len() > pending_limit { return Err(DecodeError::TooLarge); }
        if self.finished() { return Ok(()); }
        if base64 {
            return crate::mime_transfer::transfer(
                &mut self.quantum, false, 0, &[], raw, finish, |bytes| append(out, bytes, limit).ok(),
            ).ok_or(DecodeError::TooLarge);
        }

        const TEXT: i32 = 0;
        const EQUALS: i32 = 1;
        const HEX: i32 = 2;
        const DOUBLE: i32 = 3;
        const DOUBLE_CR: i32 = 4;
        const CR: i32 = 5;
        let [mut second, mut phase, _] = self.quantum;
        for &byte in raw {
            let previous = core::mem::replace(&mut phase, TEXT);
            match previous {
                EQUALS => {
                    match byte {
                        b'=' => { append(out, b"=", limit)?; phase = DOUBLE; }
                        b'\n' => {}
                        b if display_space(b) => self.hold(&[b'=', b], pending_limit, limit)?,
                        b => { second = i32::from(b); phase = HEX; }
                    }
                    continue;
                }
                HEX => {
                    let first = second as u8;
                    if let Some((a, b)) = hex(first).zip(hex(byte)) {
                        append(out, &[(a << 4) | b], limit)?;
                    } else {
                        append(out, &[b'=', first, byte], limit)?;
                    }
                    continue;
                }
                DOUBLE | DOUBLE_CR if byte == b'\n' => continue,
                DOUBLE if byte == b'\r' => { phase = DOUBLE_CR; continue; }
                CR | DOUBLE_CR if byte != b'\n' => append(out, b"\r", limit)?,
                TEXT | DOUBLE | CR => {}
                _ => return Err(DecodeError::Invalid),
            }
            match byte {
                b'\r' => phase = CR,
                b'\n' => {
                    if self.blanks.first() != Some(&b'=') { append(out, b"\r\n", limit)?; }
                    self.blanks.clear();
                }
                b if display_space(b) => self.hold(&[b], pending_limit, limit)?,
                b => {
                    if !self.blanks.is_empty() {
                        append(out, &self.blanks, limit)?;
                        self.blanks.clear();
                    }
                    if b == b'=' { phase = EQUALS; } else { append(out, &[b], limit)?; }
                }
            }
        }
        if finish {
            match phase {
                EQUALS => append(out, b"=", limit)?,
                HEX => append(out, &[b'=', second as u8], limit)?,
                _ => {}
            }
            self.blanks.clear();
            phase = -1;
        }
        self.quantum = [second, phase, 0];
        Ok(())
    }
}

// Java Character.isWhitespace for a byte promoted to a code point.
fn display_space(byte: u8) -> bool {
    matches!(byte, b'\t'..=b'\r' | 0x1c..=0x20)
}

fn quoted_printable(mut raw: &[u8], limit: usize) -> Result<Vec<u8>, DecodeError> {
    let mut out = Vec::new();
    while let Some((&byte, rest)) = raw.split_first() {
        match byte {
            b'=' => {
                if let Some(tail) = rest.strip_prefix(b"\r\n").or_else(|| rest.strip_prefix(b"\n")) {
                    raw = tail;
                    continue;
                }
                let [a, b, tail @ ..] = rest else { return Err(DecodeError::Invalid) };
                let value = (hex(*a).ok_or(DecodeError::Invalid)? << 4)
                    | hex(*b).ok_or(DecodeError::Invalid)?;
                append(&mut out, &[value], limit)?;
                raw = tail;
            }
            b' ' | b'\t' => {
                let len = raw.iter().position(|&b| b != b' ' && b != b'\t').unwrap_or(raw.len());
                let (space, tail) = raw.split_at(len);
                // RFC 2045: discard literal trailing transport whitespace, not escaped whitespace.
                if !tail.is_empty() && !tail.starts_with(b"\r\n") && !tail.starts_with(b"\n") {
                    append(&mut out, space, limit)?;
                }
                raw = tail;
            }
            _ => {
                append(&mut out, &[byte], limit)?;
                raw = rest;
            }
        }
    }
    Ok(out)
}

/// Legacy display-only recovery for malformed Q words. Replace underscores
/// before ASCII conversion (so trailing ones survive a whitespace trim).
/// One '?' per non-ASCII scalar or unmatched surrogate, as in String.getBytes.
pub fn recover_q_word(value: &[u16]) -> Result<Vec<u8>, DecodeError> {
    let extra = value.iter().filter(|&&unit| unit == b'_' as u16).count() * 2;
    let mut raw = Vec::new();
    let capacity = value.len().checked_add(extra).ok_or(DecodeError::TooLarge)?;
    raw.try_reserve_exact(capacity).map_err(|_| DecodeError::TooLarge)?;
    for scalar in core::char::decode_utf16(value.iter().copied()) {
        match scalar {
            Ok('_') => raw.extend_from_slice(b"=20"),
            Ok(ch) if ch.is_ascii() => raw.push(ch as u8),
            _ => raw.push(b'?'),
        }
    }
    decode_display(&raw, "quoted-printable", raw.len().saturating_mul(2))
}

#[cfg(test)]
mod recovery_tests {
    use super::*;

    #[test]
    fn display_fragments_keep_legacy_escapes_and_eol_at_every_split() {
        for (base64, raw, expected) in [
            (true, b"S!G Vs\r\nbG8=ignored".as_slice(), b"Hello".as_slice()),
            (true, b"SGVsbG8", b"Hel"),
            (false, b"a=\r\nb=20=3d", b"ab ="),
            (false, b"a==\r\nb==\nc==\rd", b"a=b=c=\rd"),
            (false, b"a=Z\nb=\rc= \td \r!\r", b"a=Z\nb=\rc= \td\r !"),
            (false, b"=x", b"=x"),
            (false, b"= \t\n=41  \r\nend=", b"A\r\nend="),
        ] {
            for split in 0..=raw.len() {
                let mut decoder = DisplayDecoder::default();
                let mut out = Vec::new();
                for chunk in [&raw[..split], &raw[split..]] {
                    decoder.feed(chunk, base64, false, 16, &mut out, expected.len()).unwrap();
                }
                decoder.feed(b"", base64, true, 16, &mut out, expected.len()).unwrap();
                assert!(decoder.finished());
                assert_eq!(out, expected);
            }
        }
        assert_eq!(decode_display(b"    \n", "quoted-printable", 2).unwrap(), b"\r\n");
        assert_eq!(decode_display(b"    x", "quoted-printable", 2), Err(DecodeError::TooLarge));
    }

    #[test]
    fn malformed_q_words_preserve_literal_escapes_and_surviving_spaces() {
        for (wire, expected) in [("=ZZ_\u{1f319}", "=ZZ ?"), ("trailing_", "trailing "),
            ("trailing ", "trailing"), ("one\ntwo", "one\r\ntwo")] {
            assert_eq!(recover_q_word(&wire.encode_utf16().collect::<Vec<_>>()).unwrap(), expected.as_bytes());
        }
        assert_eq!(recover_q_word(&[0xd802]).unwrap(), b"?");
    }
}
