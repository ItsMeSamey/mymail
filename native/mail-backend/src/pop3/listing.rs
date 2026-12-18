//! Allocation-free POP3 listings. Offsets into the supplied Latin-1 or UTF-16
//! packet keep UIDLs opaque; only the host materializes retained message IDs.
pub const ROWS: usize = 64;
pub const BYTES: usize = 8192;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
#[repr(u8)]
pub enum Line {
    #[default]
    Fresh,
    Erased,
    Dot,
    Text,
}

pub struct Frame {
    pub used: usize,
    pub written: usize,
    pub lines: usize,
    pub line: Line,
    pub done: bool,
    // The one candidate dot was in a previously consumed window.
    pub retract: bool,
}

/// Compact complete or partial normalized lines into the consumed prefix only.
/// Stop at the first old batch boundary, never in the middle of a long line.
pub fn frame(bytes: &mut [u8], mut line: Line, rows_left: usize, bytes_left: usize) -> Frame {
    use Line::*;
    let mut written = 0;
    let mut lines = 0;
    for i in 0..bytes.len() {
        let byte = bytes[i];
        match byte {
            b'\r' => {
                if line == Fresh { line = Erased; }
            }
            b'\n' => {
                if line == Dot {
                    return Frame { used: i + 1, written: written.saturating_sub(1),
                        lines, line: Fresh, done: true, retract: written == 0 };
                }
                bytes[written] = byte;
                written += 1;
                lines += 1;
                line = Fresh;
                if lines == rows_left || written >= bytes_left {
                    return Frame { used: i + 1, written, lines, line, done: false, retract: false };
                }
            }
            _ => {
                line = if matches!(line, Fresh | Erased) && byte == b'.' { Dot } else { Text };
                bytes[written] = byte;
                written += 1;
            }
        }
    }
    Frame { used: bytes.len(), written, lines, line, done: false, retract: false }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Kind { Uids(i32, i32), Sizes, Deletion, Stat, Uid, Size }

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Error { Invalid = -1, Numeric = -2, Missing = -3 }

fn unit(value: impl Into<u32>) -> u32 { value.into() }

fn number<T: Copy + Into<u32>>(token: &[T]) -> Result<i32, Error> {
    if token.is_empty() { return Err(Error::Missing); }
    let mut value = 0i32;
    for &c in token {
        let digit = unit(c).wrapping_sub(48);
        if digit > 9 { return Err(Error::Numeric); }
        value = value.checked_mul(10).and_then(|n| n.checked_add(digit as i32)).ok_or(Error::Numeric)?;
    }
    Ok(value)
}

/// Each row contains [message number, UID start, UID end], [number, octets, 0]
/// or [STAT count, 0, 0]. Never use partial output after an error.
pub fn parse<T: Copy + Into<u32>>(packet: &[T], kind: Kind, rows: &mut [i32]) -> Result<usize, Error> {
    use Kind::*;
    if packet.len() > i32::MAX as usize { return Err(Error::Invalid); }
    let single = matches!(kind, Uid | Size | Stat);
    let mut count = 0;
    let mut offset = 0;
    let mut slots = rows.chunks_exact_mut(3);
    while offset < packet.len() {
        let begin = offset;
        let rest = &packet[begin..];
        let n = rest.iter().position(|&c| unit(c) == 10).unwrap_or(rest.len());
        offset += n + 1;
        if single && n != rest.len() { return Err(Error::Invalid); }
        let line = &rest[..n];
        if line.first().is_some_and(|&c| unit(c) == 32) { return Err(Error::Invalid); }

        // Accept repeated spaces and servers that repeat +OK on every UIDL row.
        let mut pos = 0;
        let mut word = || {
            while pos < n && unit(line[pos]) == 32 { pos += 1; }
            let start = pos;
            while pos < n && unit(line[pos]) != 32 { pos += 1; }
            (pos > start).then_some((begin + start, &line[start..pos]))
        };
        let (_, head) = word().unwrap_or_default();
        let ok = head.iter().copied().map(unit).eq(b"+OK".iter().copied().map(u32::from));
        if single && !ok { return Err(Error::Invalid); }
        let id = if ok { word().ok_or(Error::Missing)?.1 } else { head };
        let field = word();
        if matches!(kind, Uids(..)) && field.is_none() { continue; }
        let num = number(id)?;
        if kind != Stat && num == 0 { return Err(Error::Numeric); }
        // Keep validating the entire UIDL batch, even when no row will cross JNI.
        if let Uids(first, last) = kind {
            if !(first..=last).contains(&num) { continue; }
        }
        let slot = slots.next().ok_or(Error::Invalid)?;
        let row = match kind {
            Stat => [num, 0, 0],
            Sizes | Size => [num, number(field.ok_or(Error::Missing)?.1)?, 0],
            Uids(..) | Uid | Deletion => {
                let (start, uid) = field.ok_or(Error::Invalid)?;
                if kind == Deletion && word().is_some() { return Err(Error::Invalid); }
                [num, start as i32, (start + uid.len()) as i32]
            }
        };
        slot.copy_from_slice(&row);
        count += 1;
    }
    Ok(count)
}

#[cfg(test)]
mod tests {
    use super::{frame, parse, Error, Kind::*, Line};
    use alloc::vec::Vec;

    const ALL_UIDS: super::Kind = Uids(1, i32::MAX);

    #[test]
    fn uid_window_keeps_wire_offsets_and_validates_omitted_rows() {
        let packet = b"1 old\n+OK  4  z\xff\n3\n2 a\n2 b\n5 new\n";
        let mut rows = [0; 9];
        assert_eq!(parse(packet, Uids(2, 4), &mut rows), Ok(3));
        assert_eq!([rows[0], rows[3], rows[6]], [4, 2, 2]);
        assert_eq!(&packet[rows[1] as usize..rows[2] as usize], b"z\xff");
        assert_eq!(parse(packet, Uids(6, 7), &mut []), Ok(0));
        assert_eq!(parse(b"2 a\n0 outside", Uids(2, 2), &mut rows), Err(Error::Numeric));
        assert_eq!(parse(b"2 a\n2147483648 outside", Uids(2, 2), &mut rows), Err(Error::Numeric));
        assert_eq!(parse(b"2147483647 end", ALL_UIDS, &mut rows), Ok(1));
    }

    #[test]
    fn compact_windows_keep_raw_suffix_and_opaque_uids() {
        let wire = b"1 a\r\x80\xff\0\r\n2\n3 z\n\r.\r\r\n+OK next";
        for width in 1..=wire.len() {
            let mut output = Vec::new();
            let mut line = Line::Fresh;
            let mut used = 0;
            let mut lines = 0;
            for part in wire.chunks(width) {
                let mut input = part.to_vec();
                let step = frame(&mut input, line, 64 - lines, 8192 - output.len());
                assert_eq!(&input[step.used..], &part[step.used..]);
                if step.retract { assert_eq!(output.pop(), Some(b'.')); }
                output.extend_from_slice(&input[..step.written]);
                used += step.used;
                lines += step.lines;
                line = step.line;
                if step.done { break; }
            }
            assert_eq!(lines, 3);
            assert_eq!(&wire[used..], b"+OK next");
            let mut rows = [0; 6];
            assert_eq!(parse(&output, ALL_UIDS, &mut rows), Ok(2));
            assert_eq!(&output[rows[1] as usize..rows[2] as usize], b"a\x80\xff\0");
            assert_eq!(rows[3], 3);
        }
    }

    #[test]
    fn packet_limits_stop_after_a_row_not_at_an_arbitrary_byte() {
        let mut wire = *b"\r\n\r\n3 UID\r\n.\r\n";
        let first = frame(&mut wire, Line::Fresh, 2, 8192);
        assert_eq!((first.used, first.written, first.lines), (4, 2, 2));
        assert_eq!(&wire[4..], b"3 UID\r\n.\r\n");
        let last = frame(&mut wire[4..], Line::Fresh, 64, 3);
        assert_eq!((last.used, last.written, last.lines), (7, 6, 1));
        assert_eq!(&wire[11..], b".\r\n");
    }

    #[test]
    fn repeated_spaces_opaque_ids_prefix_and_missing_rows() {
        let mut rows = [0; 6];
        let packet = b"1   a+1\n2\n+OK  3  b-2\n";
        assert_eq!(parse(packet, ALL_UIDS, &mut rows), Ok(2));
        assert_eq!(rows[0], 1);
        assert_eq!(rows[3], 3);
        assert_eq!(&packet[rows[1] as usize..rows[2] as usize], b"a+1");
        assert_eq!(&packet[rows[4] as usize..rows[5] as usize], b"b-2");
        assert!(parse(packet, Deletion, &mut rows).is_err());
        assert!(parse(b"1 a extra", Deletion, &mut rows).is_err());
        let text: Vec<u16> = "+OK 2 abc".encode_utf16().collect();
        assert_eq!(parse(&text, Uid, &mut rows), Ok(1));
        assert_eq!(rows[..3], [2, 6, 9]);
    }

    #[test]
    fn stat_sizes_and_bad_numbers() {
        let mut rows = [0; 6];
        assert_eq!(parse(b"+OK 0 0", Stat, &mut rows), Ok(1));
        assert_eq!(parse(b"1 0\n2 2147483647\n", Sizes, &mut rows), Ok(2));
        assert_eq!(rows, [1, 0, 0, 2, i32::MAX, 0]);
        assert_eq!(parse(b"+OK 1 42", Size, &mut rows), Ok(1));
        assert_eq!(parse(b"0 abc", Deletion, &mut rows), Err(Error::Numeric));
        assert_eq!(parse(b"2147483648 abc", ALL_UIDS, &mut rows), Err(Error::Numeric));
        assert_eq!(parse(b"wrong abc", ALL_UIDS, &mut rows), Err(Error::Numeric));
        assert!(parse(b"1 0\n2 0", Sizes, &mut rows[..3]).is_err());
    }
}
