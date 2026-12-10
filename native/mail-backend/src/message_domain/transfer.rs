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
            b'A'..=b'Z' => byte - b'A',
            b'a'..=b'z' => byte - b'a' + 26,
            b'0'..=b'9' => byte - b'0' + 52,
            b'+' => 62,
            b'/' => 63,
            b'=' => PAD,
            _ => return Err(DecodeError::Invalid),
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

fn hex(byte: u8) -> Option<u8> {
    Some(match byte {
        b'0'..=b'9' => byte - b'0',
        b'a'..=b'f' => byte - b'a' + 10,
        b'A'..=b'F' => byte - b'A' + 10,
        _ => return None,
    })
}
