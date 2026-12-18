//! Bounded MIME body transfer for streaming attachment and text serialization.
pub mod quoted;
pub mod text_size;
pub mod mcp_wire;
use core::slice;

/// A multipart needs only two equal-width runs, reused across all children:
/// CRLF + open marker, then the closing marker. The CRLF at either seam
/// belongs to the framing, never to the source part or preamble.
pub struct MultipartFrames {
    bytes: alloc::vec::Vec<u8>,
    children: usize,
    preamble: bool,
}

impl MultipartFrames {
    pub fn new(boundary: &[u8], children: usize, preamble: bool) -> Option<Self> {
        let mut bytes = alloc::vec::Vec::new();
        bytes.try_reserve_exact(boundary.len().checked_add(6)?.checked_mul(2)?).ok()?;
        bytes.extend_from_slice(b"\r\n--");
        bytes.extend_from_slice(boundary);
        bytes.extend_from_slice(b"\r\n--");
        bytes.extend_from_slice(boundary);
        bytes.extend_from_slice(b"--\r\n");
        Some(Self { bytes, children, preamble })
    }

    pub fn bytes(&self) -> &[u8] { &self.bytes }

    /// Emit one marker before each child, then a final frame. An empty
    /// multipart still contains an opening marker (but no phantom child).
    pub fn visit<E>(&self, mut emit: impl FnMut(core::ops::Range<usize>, Option<usize>) -> Result<(), E>)
        -> Result<(), E>
    {
        let width = self.bytes.len() / 2;
        let start = if self.preamble { 0 } else { 2 };
        if self.children == 0 { return emit(start..self.bytes.len(), None); }
        emit(start..width, Some(0))?;
        for index in 1..self.children { emit(0..width, Some(index))?; }
        emit(width - 2..self.bytes.len(), None)
    }
}

#[cfg(test)]
#[test]
fn multipart_framing_does_not_insert_a_body_or_consume_one_on_failure() {
    for (count, preamble, expected) in [
        (0, false, b"--b\r\n--b--\r\n".as_slice()),
        (0, true, b"\r\n--b\r\n--b--\r\n"),
        (1, true, b"\r\n--b\r\n0\r\n--b--\r\n"),
        (2, false, b"--b\r\n0\r\n--b\r\n1\r\n--b--\r\n"),
    ] {
        let frames = MultipartFrames::new(b"b", count, preamble).unwrap();
        let mut actual = alloc::vec::Vec::new();
        frames.visit(|range, child| {
            actual.extend_from_slice(&frames.bytes[range]);
            if let Some(i) = child { actual.push(b'0' + i as u8); }
            Ok::<(), ()>(())
        }).unwrap();
        assert_eq!(actual, expected);
    }
    let frames = MultipartFrames::new(b"b", 3, false).unwrap();
    let mut callbacks = 0;
    assert_eq!(frames.visit(|_, _| { callbacks += 1; Err(42) }), Err(42));
    assert_eq!(callbacks, 1);
}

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
    encode_terminated(input, output, b"\r\n")
}

fn encode_terminated(input: &[u8], output: &mut [u8], suffix: &[u8]) -> Option<usize> {
    if input.len() > 57 { return None; }
    if input.is_empty() { return Some(0); }
    let size = input.len().div_ceil(3) * 4;
    if output.len() < size + suffix.len() { return None; }
    for (triple, group) in input.chunks(3).zip(output[..size].chunks_exact_mut(4)) {
        let a = triple[0];
        let b = triple.get(1).copied().unwrap_or(0);
        let c = triple.get(2).copied().unwrap_or(0);
        let bits = u32::from_be_bytes([0, a, b, c]);
        group.copy_from_slice(&quartet(bits, triple.len() as i32));
    }
    output[size..size + suffix.len()].copy_from_slice(suffix);
    Some(size + suffix.len())
}

/// Compose and Android attachment snapshots agree on padding and wrapping, but
/// Android Base64.DEFAULT stores LF, not wire CRLF. Neither adds an empty final
/// line (unlike the historical streaming Base64OutputStream profile).
#[derive(Clone, Copy, PartialEq)]
pub enum AttachmentFormat { Raw, Mime, Android }

#[derive(Debug, PartialEq)]
pub enum CopyError<E> { Source(E), Sink(E), InvalidRead, Overflow }

/// Each read may return fewer bytes than requested. Commit only complete blocks
/// and the final partial block; the caller discards the sink on any error.
pub fn copy_attachment<E>(format: AttachmentFormat,
    mut read: impl FnMut(u64, &mut [u8]) -> Result<usize, E>,
    mut write: impl FnMut(&[u8]) -> Result<(), E>,
) -> Result<(), CopyError<E>> {
    const LINES: usize = 72;
    let mut input = [0u8; 57 * LINES];
    let mut offset = 0u64;
    let mut used = 0;
    let suffix: &[u8] = if format == AttachmentFormat::Android { b"\n" } else { b"\r\n" };
    loop {
        let count = read(offset, &mut input[used..]).map_err(CopyError::Source)?;
        if count > input.len() - used { return Err(CopyError::InvalidRead); }
        offset = offset.checked_add(count as u64).ok_or(CopyError::Overflow)?;
        used += count;
        if count != 0 && used != input.len() { continue; }
        if used != 0 && format != AttachmentFormat::Raw {
            let mut encoded = [0u8; 78 * LINES];
            let mut written = 0;
            for line in input[..used].chunks(57) {
                written += encode_terminated(line, &mut encoded[written..], suffix).ok_or(CopyError::InvalidRead)?;
            }
            write(&encoded[..written]).map_err(CopyError::Sink)?;
        } else if used != 0 {
            write(&input[..used]).map_err(CopyError::Sink)?;
        }
        if count == 0 { return Ok(()); }
        used = 0;
    }
}

#[cfg(test)]
#[test]
fn android_snapshot_lf_and_same_final_padding_across_short_reads() {
    use alloc::vec::Vec;
    for size in [0usize, 1, 2, 3, 56, 57, 58, 4104, 4105, 9000] {
        let mut output = Vec::new();
        copy_attachment(AttachmentFormat::Android, |offset, part| {
            let n = part.len().min(29).min(size - offset as usize);
            part[..n].fill(0);
            Ok::<_, ()>(n)
        }, |block| { output.extend_from_slice(block); Ok(()) }).unwrap();
        assert_eq!(output.len(), size.div_ceil(3) * 4 + size.div_ceil(57));
        assert_eq!(output.iter().filter(|&&b| b == b'=').count(), (3 - size % 3) % 3);
        for line in output.chunks(77) {
            assert_eq!(line.last(), Some(&b'\n'));
            assert!(line[..line.len() - 1].iter().all(|&b| b == b'A' || b == b'='));
        }
    }
    assert_eq!(copy_attachment(AttachmentFormat::Android, |_, _| Ok::<_, ()>(usize::MAX), |_| Ok(())),
        Err(CopyError::InvalidRead));
    assert_eq!(copy_attachment(AttachmentFormat::Android, |_, buf| Ok(buf.len()), |_| Err(3)),
        Err(CopyError::Sink(3)));
}

pub(crate) fn sextet(byte: u8) -> Option<u8> {
    Some(match byte {
        b'A'..=b'Z' => byte - b'A',
        b'a'..=b'z' => byte - b'a' + 26,
        b'0'..=b'9' => byte - b'0' + 52,
        b'+' => 62,
        b'/' => 63,
        _ => return None,
    })
}

/// Scratch storage for one write. A negative length means the separate EOF
/// call; a negative capacity means there is no detached array to reuse.
/// Keep the previous rounding classes and reserve the split quantum even
/// when the last line was exactly full. All products fit i64 for i32 inputs.
pub fn transfer_capacity(state: &[i32; 3], encode: bool, width: i32, separator: i32,
                         length: i32, reuse: i32) -> Option<i32> {
    let [_, used, column] = *state;
    if length < -1 || separator < 0 || used < 0 || used >= (if encode { 3 } else { 4 }) || column < 0 {
        return None;
    }
    let units = i64::from(length.max(0)) + i64::from(used);
    let required = if encode {
        let groups = if length == -1 { 1 } else { units / 3 };
        let endings = if width <= 0 { 0 } else if length == -1 { 1 } else {
            (i64::from(column) + groups) / ((i64::from(width) + 3) / 4)
        };
        groups * 4 + endings * i64::from(separator)
    } else {
        (units / 4) * 3 + 2
    };
    let bytes = i32::try_from(required).ok()?;
    Some(match bytes {
        _ if bytes <= reuse => reuse,
        ..=256 => 256,
        ..=8192 => 8192,
        ..=16384 => 16384,
        _ => bytes,
    })
}

/// Streaming MIME adapter state: partial quantum, number of input units
/// (-1 means closed), and quartets on the current line. No owned native handle.
/// The caller commits this snapshot only after its output buffer is complete.
/// This legacy noise-tolerant decode is NOT the strict message import decoder.
pub fn transfer(state: &mut [i32; 3], encode: bool, width: i32, separator: &[u8],
                input: &[u8], finish: bool, mut emit: impl FnMut(&[u8]) -> Option<()>) -> Option<()> {
    let [pending, mut used, mut column] = *state;
    if used == -1 { return Some(()); }
    if used < 0 || used >= (if encode { 3 } else { 4 }) || column < 0 { return None; }
    let mut bits = pending as u32;
    if encode {
        let limit = (width.max(0) as u32).div_ceil(4) as i32;
        let mut rest = input;
        while !rest.is_empty() {
            if limit == 19 && column == 0 && used == 0 && separator == b"\r\n" && rest.len() >= 57 {
                let mut line = [0; 78];
                encode_line(&rest[..57], &mut line)?;
                emit(&line)?;
                rest = &rest[57..];
                continue;
            }
            bits = bits << 8 | u32::from(rest[0]);
            rest = &rest[1..];
            used += 1;
            if used != 3 { continue; }
            emit(&quartet(bits, 3))?;
            used = 0;
            bits = 0;
            if limit > 0 {
                column = column.checked_add(1)?;
                if column >= limit { emit(separator)?; column = 0; }
            }
        }
        if finish {
            if used != 0 { emit(&quartet(bits << (8 * (3 - used)), used))?; }
            // Historical OutputStream appends one final separator even on
            // empty input and immediately after an exactly complete line.
            if limit > 0 { emit(separator)?; }
        }
    } else {
        for &byte in input {
            if byte == b'=' {
                if used >= 2 {
                    let tail = (bits << (6 * (4 - used))).to_be_bytes();
                    emit(&tail[1..used as usize])?;
                }
                used = -1;
                break;
            }
            let Some(digit) = sextet(byte) else { continue };
            bits = bits << 6 | u32::from(digit);
            used += 1;
            if used == 4 {
                emit(&bits.to_be_bytes()[1..])?;
                bits = 0;
                used = 0;
            }
        }
    }
    *state = if finish || used < 0 { [0, -1, 0] } else { [bits as i32, used, column] };
    Some(())
}

fn quartet(bits: u32, used: i32) -> [u8; 4] {
    let at = |shift: u32| ALPHABET[((bits >> shift) & 63) as usize];
    [at(18), at(12), if used >= 2 { at(6) } else { b'=' }, if used == 3 { at(0) } else { b'=' }]
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec::Vec;

    fn stream(data: &[u8], split: usize, encode: bool, width: i32, sep: &[u8]) -> Vec<u8> {
        let mut state = [0; 3];
        let mut out = Vec::new();
        for (part, finish) in [(&data[..split], false), (&data[split..], false), (&[][..], true), (&[][..], true)] {
            transfer(&mut state, encode, width, sep, part, finish, |bytes| {
                out.extend_from_slice(bytes);
                Some(())
            }).unwrap();
        }
        out
    }

    #[test]
    fn packet_capacity_matches_split_columns_reuse_and_java_array_bounds() {
        let empty = &[0; 3];
        let pending = &[0, 2, 18];
        assert_eq!(transfer_capacity(empty, true, 76, 2, 1, -1), Some(256));
        assert_eq!(transfer_capacity(empty, true, 76, 2, 192, 256), Some(8192));
        assert_eq!(transfer_capacity(pending, true, 76, 2, 1, 5), Some(256));
        assert_eq!(transfer_capacity(pending, true, 76, 2, 1, 6), Some(6));
        assert_eq!(transfer_capacity(empty, true, 76, 2, -1, 6), Some(6));
        assert_eq!(transfer_capacity(empty, true, 76, 2, 8192, 8192), Some(16384));
        assert_eq!(transfer_capacity(empty, true, 5, 1, 12288, 16384), Some(18432));
        assert_eq!(transfer_capacity(empty, true, 0, 2, 12288, -1), Some(16384));
        assert_eq!(transfer_capacity(empty, true, i32::MAX, 2, 3, 4), Some(4));
        assert_eq!(transfer_capacity(empty, true, 4, i32::MAX, 3, -1), None);
        assert_eq!(transfer_capacity(empty, true, 0, 0, i32::MAX, -1), None);
        assert_eq!(transfer_capacity(&[0, 3, 0], false, 76, 2, 1, 5), Some(5));
        assert_eq!(transfer_capacity(empty, false, 76, 2, 4, 5), Some(5));
    }

    #[test]
    fn stream_keeps_legacy_close_padding_noise_and_split_lines() {
        for split in 0..=5 {
            assert_eq!(stream(b"abcde", split, true, 4, b"\r\n"), b"YWJj\r\nZGU=\r\n");
            assert_eq!(stream(b"abcde", split, true, 0, b"!"), b"YWJjZGU=");
        }
        let noisy = b"Y? WJ\r\njZGU=more";
        for split in 0..=noisy.len() {
            assert_eq!(stream(noisy, split, false, 0, b""), b"abcde");
        }
        assert_eq!(stream(b"YQ=", 1, false, 0, b""), b"a");
        assert!(stream(b"YQ", 1, false, 0, b"").is_empty());
        assert_eq!(stream(b"", 0, true, 76, b"\r\n"), b"\r\n");
        let exact = [b'a'; 57];
        let expected = [b"YWFh".repeat(19), b"\r\n\r\n".to_vec()].concat();
        for split in 0..=57 { assert_eq!(stream(&exact, split, true, 76, b"\r\n"), expected); }
    }
}
