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
        for (triple, group) in source.chunks_exact(3).zip(line[..76].chunks_exact_mut(4)) {
            let (a, b, c) = (triple[0], triple[1], triple[2]);
            group[0] = ALPHABET[(a >> 2) as usize];
            group[1] = ALPHABET[(((a & 3) << 4) | (b >> 4)) as usize];
            group[2] = ALPHABET[(((b & 15) << 2) | (c >> 6)) as usize];
            group[3] = ALPHABET[(c & 63) as usize];
        }
        line[76..].copy_from_slice(b"\r\n");
    }
}
