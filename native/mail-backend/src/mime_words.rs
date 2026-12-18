//! RFC 2047 charset, Q/B selection and word splitting adapted from Apache James
//! mime4j EncoderUtil and the mail fork's EncoderUtil.java (Apache License 2.0).
use alloc::{string::String, vec::Vec};
use core::{char::decode_utf16, ffi::c_void, slice};

const BASE64: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
use crate::mime_encode::HEX;

fn q_literal(b: u8) -> bool {
    b.is_ascii_graphic() && !b"=_?\"#$%&'(),.:;<>@[\\]^`{|}~".contains(&b)
}

fn emit_word(bytes: &[u8], base64: bool, out: &mut String) {
    if base64 {
        for chunk in bytes.chunks(3) {
            let a = chunk[0];
            let b = chunk.get(1).copied().unwrap_or(0);
            let c = chunk.get(2).copied().unwrap_or(0);
            out.push(BASE64[(a >> 2) as usize] as char);
            out.push(BASE64[((a << 4 | b >> 4) & 63) as usize] as char);
            out.push(if chunk.len() > 1 { BASE64[((b << 2 | c >> 6) & 63) as usize] as char } else { '=' });
            out.push(if chunk.len() > 2 { BASE64[(c & 63) as usize] as char } else { '=' });
        }
    } else {
        for &b in bytes {
            if b == b' ' { out.push('_'); }
            else if q_literal(b) { out.push(b as char); }
            else {
                out.push('=');
                out.push(HEX[(b >> 4) as usize] as char);
                out.push(HEX[(b & 15) as usize] as char);
            }
        }
    }
}

fn words(text: &[u16], bytes: &[u8], prefix: &str, base64: bool, column: &mut usize, fold: bool, out: &mut String) {
    let length = if base64 {
        bytes.len().div_ceil(3) * 4
    } else {
        bytes.iter().map(|&b| if b == b' ' || q_literal(b) { 1 } else { 3 }).sum()
    };
    let word_len = prefix.len() + length + 2;
    if word_len > 75 {
        let mut mid = text.len() / 2;
        if matches!(text[mid - 1], 0xd800..=0xdbff) { mid -= 1; }
        let (left, right) = text.split_at(mid);
        let left_bytes = decode_utf16(left.iter().copied()).map(|c| c.unwrap_or('?').len_utf8()).sum();
        let (a, b) = bytes.split_at(left_bytes);
        words(left, a, prefix, base64, column, fold, out);
        words(right, b, prefix, base64, column, fold, out);
        return;
    }
    if !out.is_empty() {
        if fold && *column + 1 + word_len > 76 {
            out.push_str("\r\n");
            *column = 0;
        }
        out.push(' ');
        *column += 1;
    }
    out.push_str(prefix);
    emit_word(bytes, base64, out);
    out.push_str("?=");
    *column += word_len;
}

/// Encode one RFC 2047 header value. `None` means the original ASCII value
/// already fits; callers retain it verbatim. This is the shared native owner
/// used by both the historical ABI and the portable composer builder.
pub(crate) fn encode_words(text: &[u16], used: i32) -> Option<String> {
    if used >= 0 && used as usize + text.len() <= 78 && text.iter().all(|&c| matches!(c, 9 | 10 | 13 | 32..=126)) {
        return None;
    }
    let utf8 = text.iter().any(|&c| c > 127);
    let mut bytes = Vec::with_capacity(text.len());
    for c in decode_utf16(text.iter().copied()) {
        bytes.extend_from_slice(c.unwrap_or('?').encode_utf8(&mut [0; 4]).as_bytes());
    }
    let escaped = bytes.iter().filter(|&&b| b != b' ' && !q_literal(b)).count();
    let base64 = !bytes.is_empty() && (escaped as u64) * 100 / bytes.len() as u64 > 30;
    let prefix = match (utf8, base64) {
        (true, true) => "=?UTF-8?B?",
        (true, false) => "=?UTF-8?Q?",
        (false, true) => "=?US-ASCII?B?",
        (false, false) => "=?US-ASCII?Q?",
    };
    let mut output = String::new();
    let mut column = used.max(0) as usize;
    words(text, &bytes, prefix, base64, &mut column, used >= 0, &mut output);
    Some(output)
}

#[no_mangle]
pub unsafe extern "C" fn mail_mime_words_v1(
    data: *const u16, length: usize, used: i32, ctx: *mut c_void,
    finish: extern "C" fn(*mut c_void, *const u16, usize),
) -> bool {
    let text = unsafe { slice::from_raw_parts(data, length) };
    let Some(output) = encode_words(text, used) else { return false; };
    let result: Vec<u16> = output.encode_utf16().collect();
    finish(ctx, result.as_ptr(), result.len());
    true
}
