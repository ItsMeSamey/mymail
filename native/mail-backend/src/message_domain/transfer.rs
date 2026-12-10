//! Bounded content-transfer decoding for complete MIME body bytes.

use alloc::vec::Vec;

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
        base64(raw, max_bytes)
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
    if encoding.eq_ignore_ascii_case("base64") {
        display_base64(raw, max_decoded)
    } else if encoding.eq_ignore_ascii_case("quoted-printable") {
        display_quoted(raw, max_decoded)
    } else {
        let mut out = Vec::new();
        append(&mut out, raw, max_decoded)?;
        Ok(out)
    }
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

fn base64(raw: &[u8], limit: usize) -> Result<Vec<u8>, DecodeError> {
    const PAD: u8 = 64;
    let mut out = Vec::new();
    let mut group = [0; 4];
    let mut len = 0;
    let mut padded = false;
    for &byte in raw {
        let digit = match byte {
            b' ' | b'\t' | b'\r' | b'\n' => continue,
            b'=' => PAD,
            _ => sextet(byte).ok_or(DecodeError::Invalid)?,
        };
        if padded || (digit == PAD && len < 2) {
            return Err(DecodeError::Invalid);
        }
        group[len] = digit;
        len += 1;
        if len == 4 {
            let [a, b, c, d] = group;
            let count = match (c, d) {
                (PAD, PAD) if b & 15 == 0 => 1,
                (PAD, _) => return Err(DecodeError::Invalid),
                (_, PAD) if c & 3 == 0 => 2,
                (_, PAD) => return Err(DecodeError::Invalid),
                _ => 3,
            };
            let bytes = [(a << 2) | (b >> 4), (b << 4) | (c >> 2), (c << 6) | d];
            append(&mut out, &bytes[..count], limit)?;
            padded = count != 3;
            len = 0;
        }
    }
    if len != 0 {
        return Err(DecodeError::Invalid);
    }
    Ok(out)
}

pub(super) fn sextet(byte: u8) -> Option<u8> {
    Some(match byte {
        b'A'..=b'Z' => byte - b'A',
        b'a'..=b'z' => byte - b'a' + 26,
        b'0'..=b'9' => byte - b'0' + 52,
        b'+' => 62,
        b'/' => 63,
        _ => return None,
    })
}

// Display routines adapted from Apache James mime4j Base64InputStream and
// QuotedPrintableInputStream (Apache License 2.0), using their SILENT monitor.
fn display_base64(raw: &[u8], limit: usize) -> Result<Vec<u8>, DecodeError> {
    let mut out = Vec::new();
    let mut data = 0u32;
    let mut len = 0;
    for &byte in raw {
        if byte == b'=' {
            match len {
                2 => append(&mut out, &[(data >> 4) as u8], limit)?,
                3 => append(&mut out, &[(data >> 10) as u8, (data >> 2) as u8], limit)?,
                _ => {}
            }
            break;
        }
        if let Some(digit) = sextet(byte) {
            data = (data << 6) | u32::from(digit);
            len += 1;
            if len == 4 {
                append(&mut out, &[(data >> 16) as u8, (data >> 8) as u8, data as u8], limit)?;
                data = 0;
                len = 0;
            }
        }
    }
    Ok(out)
}

// Java Character.isWhitespace for a byte promoted to a code point.
pub(super) fn display_space(byte: u8) -> bool {
    matches!(byte, b'\t'..=b'\r' | 0x1c..=0x20)
}

#[derive(Default)]
struct PendingBlanks<'a> {
    soft_marker: &'a [u8],
    first: usize,
    end: usize,
}

impl<'a> PendingBlanks<'a> {
    fn push_space(&mut self, offset: usize) {
        if self.first == self.end {
            self.first = offset;
        }
        self.end = offset + 1;
    }

    fn flush(&mut self, raw: &[u8], out: &mut Vec<u8>, limit: usize) -> Result<(), DecodeError> {
        append(out, self.soft_marker, limit)?;
        // Pending ordinary whitespace spans contain no other bytes, apart
        // from bare CRs emitted independently by the scanner.
        for bytes in raw[self.first..self.end].split(|&byte| byte == b'\r') {
            append(out, bytes, limit)?;
        }
        *self = Self::default();
        Ok(())
    }
}

fn display_quoted(raw: &[u8], limit: usize) -> Result<Vec<u8>, DecodeError> {
    let mut out = Vec::new();
    let mut blanks = PendingBlanks::default();
    let mut last_cr = false;
    let mut pos = 0;
    while let Some(&byte) = raw.get(pos) {
        pos += 1;
        if last_cr && byte != b'\n' {
            append(&mut out, b"\r", limit)?;
        }
        last_cr = byte == b'\r';
        match byte {
            b'\r' => {}
            b'\n' => {
                if blanks.soft_marker.is_empty() {
                    append(&mut out, b"\r\n", limit)?;
                }
                blanks = PendingBlanks::default();
            }
            b'=' => {
                blanks.flush(raw, &mut out, limit)?;
                let start = pos - 1;
                if let Some(&next) = raw.get(pos) {
                    pos += 1;
                    if next == b'=' {
                        append(&mut out, b"=", limit)?;
                        if raw[pos..].starts_with(b"\n") || raw[pos..].starts_with(b"\r\n") {
                            blanks.soft_marker = &raw[pos - 1..pos];
                        }
                    } else if display_space(next) {
                        last_cr = next == b'\r' && raw.get(pos) == Some(&b'\n');
                        if next != b'\n' {
                            blanks.soft_marker = &raw[start..pos];
                        }
                    } else {
                        let third = raw.get(pos).copied();
                        pos += usize::from(third.is_some());
                        if let Some((upper, lower)) = hex(next).zip(third.and_then(hex)) {
                            append(&mut out, &[(upper << 4) | lower], limit)?;
                        } else {
                            append(&mut out, &raw[start..pos], limit)?;
                        }
                    }
                } else {
                    append(&mut out, b"=", limit)?;
                }
            }
            _ if display_space(byte) => blanks.push_space(pos - 1),
            _ => {
                blanks.flush(raw, &mut out, limit)?;
                append(&mut out, &[byte], limit)?;
            }
        }
    }
    Ok(out)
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

pub(super) fn hex(byte: u8) -> Option<u8> {
    Some(match byte {
        b'0'..=b'9' => byte - b'0',
        b'a'..=b'f' => byte - b'a' + 10,
        b'A'..=b'F' => byte - b'A' + 10,
        _ => return None,
    })
}
