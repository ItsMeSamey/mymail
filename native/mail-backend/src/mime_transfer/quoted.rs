//! Mail's text-mode Apache James mime4j 0.8.15 QuotedPrintableOutputStream
//! behavior (Apache-2.0). The optional From-space filter sees the actual wire
//! bytes *after* folding, so it neither changes column accounting nor misses
//! a prefix formed by a soft break.
use crate::mime_encode::HEX;

pub const INPUT: usize = 2048;
// Worst case: three bytes per octet, an extra break per 24 escapes,
// one pending whitespace/CR, and two extra bytes per "From " line.
pub const OUTPUT: usize = INPUT * 4 + 16;

struct Encoder<'a> {
    room: i32,
    pending: i32,
    prefix: i32,
    safe: bool,
    out: &'a mut [u8; OUTPUT],
    used: usize,
}

impl Encoder<'_> {
    fn put(&mut self, b: u8) {
        if self.safe {
            self.prefix = match (self.prefix, b) {
                (_, b'\r') => 6,
                (6, b'\n') => 0,
                (0, b'F') | (1, b'r') | (2, b'o') | (3, b'm') => self.prefix + 1,
                (4, b' ') => {
                    self.out[self.used..self.used + 3].copy_from_slice(b"=20");
                    self.used += 3;
                    self.prefix = 5;
                    return;
                }
                _ => 5,
            };
        }
        self.out[self.used] = b;
        self.used += 1;
    }

    fn symbol(&mut self, b: u8, escape: bool) {
        let width = if escape { 3 } else { 1 };
        if self.room < width {
            self.put(b'=');
            self.put(b'\r');
            self.put(b'\n');
            self.room = 75;
        }
        self.room -= width;
        if escape {
            self.put(b'=');
            self.put(HEX[(b >> 4) as usize]);
            self.put(HEX[(b & 15) as usize]);
        } else {
            self.put(b);
        }
    }

    fn resolve(&mut self, newline: bool) {
        let whitespace = self.pending as u8;
        if whitespace != 0 {
            self.symbol(whitespace, newline);
        } else if !newline && self.pending != 0 {
            self.symbol(b'\r', false);
        }
        self.pending = 0;
        if newline {
            self.put(b'\r');
            self.put(b'\n');
            // mime4j reserves one additional column after hard breaks.
            self.room = 74;
        }
    }
}

/// Zero-initialized snapshot: used columns, pending space/tab + CR flag,
/// and From prefix. No native allocation or retained JNI pointer.
pub fn block(state: &mut [i32; 3], input: &[u8], out: &mut [u8; OUTPUT],
             quote: bool, safe: bool, finish: bool) -> Option<usize> {
    let [columns, pending, prefix] = *state;
    if input.len() > INPUT || !(0..=75).contains(&columns) ||
        !matches!(pending, 0 | 9 | 32 | 256 | 265 | 288) || !(0..=6).contains(&prefix) {
        return None;
    }
    let mut e = Encoder { room: 75 - columns, pending, prefix, safe, out, used: 0 };
    for &b in input {
        if !quote { e.put(b); continue; }
        if b == b'\r' { e.pending |= 256; continue; }
        if b == b'\n' && e.pending >= 256 { e.resolve(true); continue; }
        if e.pending != 0 { e.resolve(false); }
        match b {
            b' ' | b'\t' => e.pending = i32::from(b),
            b'\n' => e.symbol(b, false),
            _ => e.symbol(b, !(32..=126).contains(&b) || matches!(b, b'.' | b'=')),
        }
    }
    if finish { e.resolve(false); }
    *state = [75 - e.room, e.pending, e.prefix];
    Some(e.used)
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec::Vec;

    fn check(input: &[u8], expect: &[u8], quote: bool, safe: bool) {
        for split in 0..=input.len() {
            let mut state = [0; 3];
            let mut out = [0; OUTPUT];
            let mut result = Vec::new();
            for (bytes, finish) in [(&input[..split], false), (&input[split..], true)] {
                let n = block(&mut state, bytes, &mut out, quote, safe, finish).unwrap();
                result.extend_from_slice(&out[..n]);
            }
            assert_eq!(result, expect);
        }
    }

    #[test]
    fn folded_from_and_pending_whitespace() {
        check(b"From .\t\r\nFrom ! =\xff ", b"From=20=2E=09\r\nFrom=20! =3D=FF ", true, true);
        check(b"From . \r\nx\nFrom ", b"From =2E=20\r\nx\nFrom ", true, false);
        check(b"From . \r\nx\nFrom ", b"From=20. \r\nx\nFrom ", false, true);
        let mut input = [b'a'; 75].to_vec();
        input.extend_from_slice(b"From here");
        let mut expect = [b'a'; 75].to_vec();
        expect.extend_from_slice(b"=\r\nFrom=20here");
        check(&input, &expect, true, true);
    }
}
