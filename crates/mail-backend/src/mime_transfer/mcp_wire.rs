//! Canonical MCP attachment wire and scalar input. No capabilities, account
//! lookup, attachment publication, MIME mutation, or transport is performed.
use alloc::vec::Vec;
use super::{encode_terminated, sextet};

pub const CHUNK: usize = 4096;
pub const WIRE: usize = 5464;

fn ascii(unit: u16) -> Option<u8> { u8::try_from(unit).ok().filter(u8::is_ascii) }

/// A positive value denotes admission. Only Decimal returns the parsed value;
/// the other kinds return 1 and leave their original strings with the caller.
pub fn scalar(raw: &[u16], kind: i32) -> i64 {
    const SLASH: u16 = b'/' as u16;
    let all = |test: fn(u8) -> bool| raw.iter().copied().all(|u| ascii(u).is_some_and(test));
    let mime_token = |part: &[u16]| {
        let start = |b: u8| b.is_ascii_lowercase() || b.is_ascii_digit();
        part.first().copied().and_then(ascii).is_some_and(start) &&
            part.iter().copied().all(|u| ascii(u).is_some_and(|b| start(b) || b"!#$&^_.+-".contains(&b)))
    };
    let ok = match kind {
        0 => raw.len() == 64 && all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b)),
        1 => (1..=128).contains(&raw.len()) &&
            raw.first().copied().and_then(ascii).is_some_and(|b| b.is_ascii_alphanumeric()) &&
            all(|b| b.is_ascii_alphanumeric() || b"._:-".contains(&b)),
        2 => raw.len() == 44 && raw[43] == b'=' as u16 &&
            raw[..42].iter().copied().all(|u| ascii(u).and_then(sextet).is_some()) &&
            ascii(raw[42]).and_then(sextet).is_some_and(|b| b & 3 == 0),
        3 => return decimal(raw).unwrap_or(0),
        4 => {
            if raw.len() > 127 || [b"application/pgp-signature".as_slice(), b"text/rfc822-headers"]
                .iter().any(|s| raw.iter().copied().eq(s.iter().copied().map(u16::from))) { return 0; }
            let Some(slash) = raw.iter().position(|&unit| unit == SLASH) else { return 0; };
            let (major, minor) = (&raw[..slash], &raw[slash + 1..]);
            ![b"multipart".as_slice(), b"message"].iter()
                .any(|s| major.iter().copied().eq(s.iter().copied().map(u16::from))) &&
                mime_token(major) && mime_token(minor)
        },
        _ => false,
    };
    ok as i64
}

fn decimal(raw: &[u16]) -> Option<i64> {
    if !(1..=19).contains(&raw.len()) || raw[0] == b'0' as u16 { return None; }
    raw.iter().try_fold(0i64, |value, &u| {
        let b = ascii(u)?.checked_sub(b'0')?;
        if b > 9 { return None; }
        value.checked_mul(10)?.checked_add(b as i64)
    })
}

/// Standard padded alphabet and zero unused bits. The old decode/re-encode
/// equality check also rejected whitespace, URL alphabet and missing padding.
pub fn decode_attachment(raw: &[u16]) -> Option<Vec<u8>> {
    if raw.len() > WIRE || raw.len() % 4 != 0 { return None; }
    let groups = raw.len() / 4;
    let mut out = Vec::with_capacity((groups * 3).min(CHUNK));
    let read = |u| ascii(u).and_then(sextet);
    for (index, group) in raw.chunks_exact(4).enumerate() {
        let a = read(group[0])?;
        let b = read(group[1])?;
        let padding = b'=' as u16;
        let tail = index + 1 == groups;
        let first = (a << 2) | (b >> 4);
        if group[2] == padding {
            if !tail || group[3] != padding || b & 15 != 0 || out.len() >= CHUNK { return None; }
            out.push(first);
        } else {
            let c = read(group[2])?;
            let second = ((b & 15) << 4) | (c >> 2);
            if group[3] == padding {
                if !tail || c & 3 != 0 || out.len() > CHUNK - 2 { return None; }
                out.extend([first, second]);
            } else {
                let d = read(group[3])?;
                if out.len() > CHUNK - 3 { return None; }
                out.extend([first, second, ((c & 3) << 6) | d]);
            }
        }
    }
    Some(out)
}

/// JDK MIME encoder format: 76 columns and CRLF between lines, never a
/// final CRLF. Distinct from the streaming composer and Android LF profiles.
pub fn encode_attachment(input: &[u8]) -> Option<Vec<u8>> {
    if input.len() > CHUNK { return None; }
    let lines = input.len().div_ceil(57);
    let mut out = Vec::with_capacity(input.len().div_ceil(3) * 4 + lines.saturating_sub(1) * 2);
    let mut scratch = [0; 78];
    for (index, line) in input.chunks(57).enumerate() {
        let suffix: &[u8] = if index + 1 == lines { b"" } else { b"\r\n" };
        let count = encode_terminated(line, &mut scratch, suffix)?;
        out.extend_from_slice(&scratch[..count]);
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::format;
    fn units(text: &str) -> Vec<u16> { text.encode_utf16().collect() }

    #[test]
    fn canonical_attachment_wire_and_jdk_mime_frame_differ_only_in_line_endings() {
        assert_eq!(decode_attachment(&[]), Some(Vec::new()));
        for value in ["YQ", "YQ=", "YQ==\n", "YR==", "YWI", "YWJ=", "YQ==YQ==", "-WJj", "ÄAAA"] {
            assert_eq!(decode_attachment(&units(value)), None);
        }
        assert_eq!(decode_attachment(&units("YQ==")).as_deref(), Some(b"a".as_slice()));
        assert_eq!(decode_attachment(&units("YWI=")).as_deref(), Some(b"ab".as_slice()));
        let fifty_eight = encode_attachment(&[0; 58]).unwrap();
        assert_eq!(&fifty_eight[..76], &[b'A'; 76]);
        assert_eq!(&fifty_eight[76..], b"\r\nAA==");
        assert_eq!(encode_attachment(&[]), Some(Vec::new()));
        assert_eq!(decode_attachment(&units(&"AAAA".repeat(1366))), None);
    }

    #[test]
    fn ascii_validation_is_checked_without_case_or_width_fallback() {
        assert_eq!(scalar(&units("9223372036854775807"), 3), i64::MAX);
        for value in ["0922", "0", "+1", "9223372036854775808", "１２"] {
            assert_eq!(scalar(&units(value), 3), 0);
        }
        assert_eq!(scalar(&units("image/x.a+b"), 4), 1);
        for value in ["Image/png", "message/rfc822", "multipart/related", "text/rfc822-headers", "text/plain; charset=utf-8", "text//plain"] {
            assert_eq!(scalar(&units(value), 4), 0);
        }
        assert_eq!(scalar(&units(&format!("{}A=", "A".repeat(42))), 2), 1);
        assert_eq!(scalar(&units(&format!("{}B=", "A".repeat(42))), 2), 0);
    }
}
