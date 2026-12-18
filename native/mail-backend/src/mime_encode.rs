//! Wire encoding for RFC 2045 and RFC 2231 structured header parameters.
use crate::mime_params::token;
use alloc::{string::{String, ToString}, vec::Vec};
use core::{char::decode_utf16, ffi::c_void, slice};

const LIMIT: usize = 78;
const PREFIX: &str = "UTF-8''";
pub(super) const HEX: &[u8] = b"0123456789ABCDEF";

/// Android's generated, unstructured fields only. Do not impose this ASCII
/// gate on received data, or conflate it with the UTF-8 draft validator.
#[derive(Debug, Copy, Clone, PartialEq, Eq)]
#[repr(u8)]
pub enum GeneratedFieldIssue { Name = 1, TooLong, Unexpected, ExpectedLf, ExpectedWsp, ExpectedVisible }

pub fn check_generated_header(name: &[u16], value: &[u16]) -> Result<(), (GeneratedFieldIssue, usize)> {
    use GeneratedFieldIssue::*;
    if name.iter().any(|&unit| !matches!(unit, 33..=57 | 59..=126)) {
        return Err((Name, 0));
    }
    let mut used = name.len().saturating_add(2);
    let mut i = 0;
    while let Some(&unit) = value.get(i) {
        match unit {
            9 | 32..=126 => { used += 1; i += 1; }
            13 => {
                i += 1;
                if value.get(i) != Some(&10) { return Err((ExpectedLf, i)); }
                if used > 998 { return Err((TooLong, i)); }
                i += 1;
                let start = i;
                while matches!(value.get(i), Some(9 | 32)) { i += 1; }
                if i == start { return Err((ExpectedWsp, i)); }
                if !matches!(value.get(i), Some(33..=126)) { return Err((ExpectedVisible, i)); }
                used = i - start;
            }
            _ => return Err((Unexpected, i)),
        }
    }
    if used > 998 { return Err((TooLong, i)); }
    Ok(())
}

#[cfg(test)]
#[test]
fn generated_field_indices_are_utf16_offsets() {
    use GeneratedFieldIssue::*;
    let check = |value: &str| check_generated_header(&[88], &value.encode_utf16().collect::<Vec<_>>());
    assert_eq!(check("A\r\n\tB"), Ok(()));
    assert_eq!(check("A\r"), Err((ExpectedLf, 2)));
    assert_eq!(check("A\r\nB"), Err((ExpectedWsp, 3)));
    assert_eq!(check("A\r\n  "), Err((ExpectedVisible, 5)));
    assert_eq!(check_generated_header(&[88], &[32, 0xd801]), Err((Unexpected, 1)));
    assert_eq!(check_generated_header(&[58], &[]), Err((Name, 0)));
    assert_eq!(check(&"x".repeat(995)), Ok(()));
    assert_eq!(check(&("x".repeat(996) + "\r\n X")), Err((TooLong, 997)));
    assert_eq!(check(&("x".repeat(995) + "\r\n " + &"y".repeat(998))), Err((TooLong, 1996)));
}

fn encoded_char(c: char, buf: &mut [u8; 12]) -> &[u8] {
    if c.is_ascii() && token(c as u16) && !b"*'%".contains(&(c as u8)) {
        buf[0] = c as u8;
        return &buf[..1];
    }
    let mut utf8 = [0; 4];
    let bytes = c.encode_utf8(&mut utf8).as_bytes();
    for (chunk, byte) in buf.chunks_exact_mut(3).zip(bytes) {
        chunk.copy_from_slice(&[b'%', HEX[(byte >> 4) as usize], HEX[(byte & 15) as usize]]);
    }
    &buf[..bytes.len() * 3]
}

fn parameter(out: &mut Vec<u16>, name: &[u16], value: &[u16]) -> Result<(), ()> {
    let start = |out: &mut Vec<u16>| {
        out.extend(";\r\n ".encode_utf16());
        out.extend_from_slice(name);
    };
    let fixed = 3 + name.len();
    if fixed + value.len() <= LIMIT && !value.is_empty() && value.iter().copied().all(token) {
        start(out);
        out.push(b'=' as u16);
        out.extend_from_slice(value);
        return Ok(());
    }
    let escaped = |c: u16| c == 34 || c == 92;
    if fixed + value.len() + 2 <= LIMIT
        && value.iter().all(|c| *c == 9 || (32..=126).contains(c))
        && fixed + value.len() + 2 + value.iter().filter(|c| escaped(**c)).count() <= LIMIT
    {
        start(out);
        out.extend("=\"".encode_utf16());
        for &c in value {
            if escaped(c) { out.push(92); }
            out.push(c);
        }
        out.push(34);
        return Ok(());
    }
    let chars = || decode_utf16(value.iter().copied()).map(|c| c.unwrap_or('?'));
    let mut buf = [0; 12];
    let available = LIMIT.checked_sub(fixed + 1 + PREFIX.len());
    let single = available.is_some_and(|space| {
        let mut used = 0;
        chars().all(|c| { used += encoded_char(c, &mut buf).len(); used <= space })
    });
    if single {
        start(out);
        out.extend("*=UTF-8''".encode_utf16());
        for c in chars() { out.extend(encoded_char(c, &mut buf).iter().copied().map(u16::from)); }
        return Ok(());
    }
    let mut chars = chars().peekable();
    let mut line = 0;
    while chars.peek().is_some() {
        start(out);
        out.push(42);
        let number = line.to_string();
        out.extend(number.encode_utf16());
        out.extend("*=".encode_utf16());
        let prefix = if line == 0 { PREFIX } else { "" };
        out.extend(prefix.encode_utf16());
        let mut space = LIMIT.checked_sub(name.len() + 5 + number.len() + prefix.len()).ok_or(())?;
        if space < 3 { return Err(()); }
        let initial = space;
        while let Some(&c) = chars.peek() {
            let encoded = encoded_char(c, &mut buf);
            if encoded.len() > space { break; }
            out.extend(encoded.iter().copied().map(u16::from));
            space -= encoded.len();
            chars.next();
        }
        if line > 0 && space == initial { return Err(()); }
        line += 1;
    }
    Ok(())
}

/// Safe native entry point for structured headers. Parameter values use the
/// same RFC 2231 folding/escaping algorithm as the existing wire ABI. The base
/// is a field value, never a header line; names must be ordinary MIME tokens.
pub(crate) fn encode_header(base: &str, parameters: &[(&str, &str)]) -> Result<String, ()> {
    if base.is_empty() || !base.is_ascii() || base.bytes().any(|b| b.is_ascii_control()) {
        return Err(());
    }
    let mut out: Vec<u16> = base.encode_utf16().collect();
    for &(name, value) in parameters {
        if name.is_empty() || !name.is_ascii() || !name.encode_utf16().all(token) {
            return Err(());
        }
        let name: Vec<u16> = name.encode_utf16().collect();
        let value: Vec<u16> = value.encode_utf16().collect();
        parameter(&mut out, &name, &value)?;
    }
    String::from_utf16(&out).map_err(|_| ())
}

fn field<'a>(rest: &mut &'a [u16]) -> Option<&'a [u16]> {
    let (size, data) = rest.split_at_checked(2)?;
    let length = ((size[0] as usize) << 16) | size[1] as usize;
    let (field, tail) = data.split_at_checked(length)?;
    *rest = tail;
    Some(field)
}

/// BODYSTRUCTURE is an internal projection of received data. Keep literal
/// UTF-16, duplicates and server order. Never use its quoting on outgoing
/// fields: the ordinary encoder must still fold and apply RFC 2231.
pub fn format_mime_fields(mut rest: &[u16], body_structure: bool) -> Option<Vec<u16>> {
    let mut out = Vec::new();
    out.try_reserve_exact(rest.len()).ok()?;
    out.extend_from_slice(field(&mut rest)?);
    while !rest.is_empty() {
        let name = field(&mut rest)?;
        let value = field(&mut rest)?;
        if !body_structure {
            parameter(&mut out, name, value).ok()?;
            continue;
        }
        let quoted = value.is_empty() || !value.iter().copied().all(token);
        let extra = name.len().checked_add(value.len())?.checked_add(7)?;
        let escapes = if quoted { value.iter().filter(|&&c| matches!(c, 34 | 92)).count() } else { 0 };
        out.try_reserve(extra.checked_add(escapes)?).ok()?;
        out.extend([59, 13, 10, 32]);
        out.extend_from_slice(name);
        out.push(61);
        if quoted {
            out.push(34);
            for &unit in value {
                if matches!(unit, 34 | 92) { out.push(92); }
                out.push(unit);
            }
            out.push(34);
        } else {
            out.extend_from_slice(value);
        }
    }
    Some(out)
}

#[cfg(test)]
#[test]
fn imap_projection_keeps_quoted_raw_units_and_parameter_order() {
    let mut fields = Vec::new();
    for value in ["text/plain", "NAME", "", "NAME", "a\\b\"雪", "X", "a+b"] {
        let units: Vec<_> = value.encode_utf16().collect();
        fields.extend([0, units.len() as u16]);
        fields.extend(units);
    }
    let expected = "text/plain;\r\n NAME=\"\";\r\n NAME=\"a\\\\b\\\"雪\";\r\n X=a+b";
    assert_eq!(format_mime_fields(&fields, true).unwrap(), expected.encode_utf16().collect::<Vec<_>>());
    fields.extend([0, 1, 120, 0, 1, 0xd811]);
    assert!(format_mime_fields(&fields, true).unwrap().ends_with(&[120, 61, 34, 0xd811, 34]));
    fields.pop();
    assert!(format_mime_fields(&fields, true).is_none());
}

#[no_mangle]
pub unsafe extern "C" fn mail_mime_encode_v1(
    data: *const u16, length: usize, ctx: *mut c_void,
    finish: extern "C" fn(*mut c_void, *const u16, usize),
) -> bool {
    // JNI holds the input string throughout this synchronous call.
    let fields = unsafe { slice::from_raw_parts(data, length) };
    let Some(out) = format_mime_fields(fields, false) else { return false };
    finish(ctx, out.as_ptr(), out.len());
    true
}
