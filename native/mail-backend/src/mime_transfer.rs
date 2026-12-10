//! Complete RFC 2045 Base64 lines for streaming attachment transfer.
use core::slice;

const ALPHABET: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

/// # Safety
/// The adapter supplies disjoint, valid buffers for `lines * 57` input bytes
/// and `lines * 78` output bytes. Each invocation starts at a line boundary.
#[no_mangle]
pub unsafe extern "C" fn mail_mime_encode_lines_v1(input: *const u8, output: *mut u8, lines: usize) {
    let input = unsafe { slice::from_raw_parts(input, lines * 57) };
    let output = unsafe { slice::from_raw_parts_mut(output, lines * 78) };
    for (source, line) in input.chunks_exact(57).zip(output.chunks_exact_mut(78)) {
        encode_line(source, line).expect("complete base64 line buffers");
    }
}

/// Encode at most 57 bytes into one padded RFC 2045 line, including CRLF.
/// Empty input produces no output. Returns None for invalid buffer sizes.
pub fn encode_line(input: &[u8], output: &mut [u8]) -> Option<usize> {
    if input.len() > 57 { return None; }
    if input.is_empty() { return Some(0); }
    let size = input.len().div_ceil(3) * 4;
    if output.len() < size + 2 { return None; }
    for (triple, group) in input.chunks(3).zip(output[..size].chunks_exact_mut(4)) {
        let a = triple[0];
        let b = triple.get(1).copied().unwrap_or(0);
        let c = triple.get(2).copied().unwrap_or(0);
        group[0] = ALPHABET[(a >> 2) as usize];
        group[1] = ALPHABET[(((a & 3) << 4) | (b >> 4)) as usize];
        group[2] = if triple.len() > 1 { ALPHABET[(((b & 15) << 2) | (c >> 6)) as usize] } else { b'=' };
        group[3] = if triple.len() > 2 { ALPHABET[(c & 63) as usize] } else { b'=' };
    }
    output[size..size + 2].copy_from_slice(b"\r\n");
    Some(size + 2)
}
