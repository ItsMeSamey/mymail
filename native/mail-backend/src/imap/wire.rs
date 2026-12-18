//! Incremental IMAP syntax. Payload bytes following a literal are opaque.
//! A descriptor packs data length (or signed decimal accumulator) above
//! continuation flags and the exact bytes to consume from the current window.

pub mod reply;

pub const BATCH: usize = 32;
pub const WINDOW: usize = 4096;
const DONE: i64 = 0;
const MORE: i64 = 1;
const ESCAPED: i64 = 2;

fn span(data: i32, consumed: usize, state: i64) -> i64 {
    ((data as i64) << 32) | (state << 16) | consumed as i64
}

fn atom_end(b: u8, mailbox: bool) -> bool {
    matches!(b, 0..=32 | 127 | b'(' | b')' | b'{' | b'"')
        || (!mailbox && matches!(b, b'[' | b']'))
}

fn atom(buf: &[u8], mailbox: bool) -> (usize, bool) {
    match buf.iter().position(|&b| atom_end(b, mailbox)) {
        Some(end) => (end, false),
        None => (buf.len(), true),
    }
}

fn quoted(buf: &mut [u8], mut escaped: bool) -> i64 {
    let mut written = 0;
    for i in 0..buf.len() {
        let b = buf[i];
        if !escaped {
            if b == b'"' { return span(written as i32, i + 1, DONE); }
            if b == b'\\' {
                escaped = true;
                continue;
            }
        }
        buf[written] = b;
        written += 1;
        escaped = false;
    }
    span(written as i32, buf.len(), if escaped { ESCAPED } else { MORE })
}

// Preserve the legacy non-negative signed decimal grammar, including +0/-0.
// No size text allocation or integer wrap on arbitrarily split declarations.
fn literal(buf: &[u8], mut n: i32) -> Option<i64> {
    for (i, &b) in buf.iter().enumerate() {
        n = match (n, b) {
            (-1, b'+') => -2,
            (-1, b'-') => -3,
            (-3 | -4, b'0') => -4,
            (-4, b'}') => return Some(span(0, i + 1, DONE)),
            (v, b'}') if v >= 0 => return Some(span(v, i + 1, DONE)),
            (v, b'0'..=b'9') if v >= -2 =>
                v.max(0).checked_mul(10)?.checked_add(i32::from(b - b'0'))?,
            _ => return None,
        };
    }
    Some(span(n, buf.len(), MORE))
}

/// [consumed byte count, UID, UID, ...]. Leave incomplete or noncanonical
/// atoms completely untouched for the general token decoder. In particular
/// never publish a prefix of a number split across transport windows.
fn search(buf: &[u8], out: &mut [i64; BATCH]) -> usize {
    let mut pos = 0;
    let mut n = 1;
    'batch: while n < BATCH {
        while matches!(buf.get(pos).copied(), Some(b' ' | b'\t')) { pos += 1; }
        if !matches!(buf.get(pos).copied(), Some(b'1'..=b'9')) { break; }
        let mut uid = 0u32;
        while let Some(b @ b'0'..=b'9') = buf.get(pos).copied() {
            let Some(next) = uid.checked_mul(10).and_then(|v| v.checked_add(u32::from(b - b'0')))
                else { break 'batch };
            uid = next;
            pos += 1;
        }
        if !matches!(buf.get(pos).copied(), Some(b' ' | b'\t' | b'\r' | b'\n')) { break; }
        out[n] = i64::from(uid);
        out[0] = pos as i64;
        n += 1;
    }
    if n == 1 { 0 } else { n }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn search_keeps_strict_boundaries_and_unread_suffix() {
        let mut words = [0; BATCH];
        let good = b" 1  2147483648\t4294967295";
        for tail in [b"\r\nx".as_slice(), b" 01 ", b" +2 ", b" 2bad ", b" 4294967296 ", b" 43"] {
            let data = [good.as_slice(), tail].concat();
            assert_eq!(search(&data, &mut words), 4);
            assert_eq!(&words[..4], &[good.len() as i64, 1, 2147483648, 4294967295]);
        }
        for size in 0..=10 {
            assert_eq!(search(&b"4294967295\r"[..size], &mut words), 0);
        }
        assert_eq!(search(&b" 8".repeat(BATCH + 4), &mut words), BATCH);
        assert_eq!(words[0], 2 * (BATCH as i64 - 1));
    }

    #[test]
    fn mailbox_and_continued_atoms_keep_their_delimiter() {
        assert_eq!(atom(b"[foo]\r", true), (5, false));
        assert_eq!(atom(b"123", false), (3, true));
        assert_eq!(atom(b"\r", false), (0, false));
    }

    #[test]
    fn quote_boundaries_and_literal_payload_are_not_consumed() {
        let mut before = *b"abc\\";
        assert_eq!(quoted(&mut before, false), span(3, 4, ESCAPED));
        let mut after = *b"\"d\\\"\"tail";
        assert_eq!(quoted(&mut after, true), span(3, 5, DONE));
        assert_eq!(&after[..3], b"\"d\"");
        assert_eq!(&after[5..], b"tail");
        assert_eq!(literal(b"214748364", -1), Some(span(214748364, 9, MORE)));
        assert_eq!(literal(b"7}\r\nabc", 214748364), Some(span(i32::MAX, 2, DONE)));
        assert_eq!(literal(b"8}", 214748364), None);
        assert_eq!(literal(b"-1}", -1), None);
        assert_eq!(literal(b"+}", -1), None);
        assert_eq!(literal(b"-0}", -1), Some(span(0, 3, DONE)));
    }
}
