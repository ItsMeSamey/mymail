//! Projection file grammar. The platform owns strict UTF conversion, GZIP
//! (including the trailer check), atomic replacement and the reader epoch.
//! Only fixed headers and lengths need to cross the storage boundary.
pub const FORMAT: i32 = 1;
pub const UNITS: i32 = 320 * 1024;
pub const HEADER: usize = 4 + 32 + 1 + 4;
const UTF8: i32 = 3 * UNITS;
const MEMBER: i32 = UTF8 + HEADER as i32 + 4096;
pub const FILE: i32 = 2 * MEMBER + 8;
pub const WIRE: i32 = 96 * 1024 + 128;
const RCW1: i32 = 0x52435731;
const RCN2: i32 = 0x52434e32;

pub fn wire(prefix: i64) -> Option<i32> {
    if (prefix >> 32) as i32 != RCW1 { return Some(0); }
    let n = prefix as i32;
    (1..=WIRE).contains(&n).then_some(n)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Read {
    Wire(i32), Legacy, Projected(i32), Canonical(i32),
}

/// Inspect at most two prefixes. Never let a projected inflater see bytes of
/// the canonical member: concatenated gzip members may be silently joined.
pub fn select(prefix: i64, after_wire: bool, canonical: bool) -> Option<Read> {
    let skip = wire(prefix)?;
    if skip != 0 { return (!after_wire).then_some(Read::Wire(skip)); }
    if (prefix >> 32) as i32 != RCN2 {
        return (!canonical).then_some(Read::Legacy);
    }
    let n = prefix as i32;
    if !(1..=MEMBER).contains(&n) { return None; }
    Some(if canonical { Read::Canonical(n) } else { Read::Projected(n) })
}

/// Return tag, offset into the second buffer, and final allocation. Replacing
/// a wire copies the legacy bytes directly without materializing a second base.
pub fn frame(first: i32, second: i32, prior: Option<i64>) -> Option<[i32; 3]> {
    if first < 0 || second < 0 { return None; }
    let (tag, offset) = if let Some(prefix) = prior {
        if !(1..=WIRE).contains(&first) || second > FILE { return None; }
        let n = wire(prefix)?;
        (RCW1, if n == 0 { 0 } else { 8 + n })
    } else {
        // As before, admission of a combined record belongs to the file writer.
        (RCN2, 0)
    };
    if offset > second { return None; }
    let size = first.checked_add(8)?.checked_add(second - offset)?;
    if tag == RCW1 && size > FILE { return None; }
    Some([tag, offset, size])
}

pub fn header(signature: &[u8; 32], span: bool, bytes: i32) -> Option<[u8; HEADER]> {
    if !(0..=UTF8).contains(&bytes) { return None; }
    let mut h = [0; HEADER];
    h[..4].copy_from_slice(&FORMAT.to_be_bytes());
    h[4..36].copy_from_slice(signature);
    h[36] = span as u8;
    h[37..].copy_from_slice(&bytes.to_be_bytes());
    Some(h)
}

pub fn inspect(h: &[u8; HEADER], signature: &[u8; 32]) -> Option<(i32, bool)> {
    if h[..4] != FORMAT.to_be_bytes() { return None; }
    let difference = h[4..36].iter().zip(signature).fold(0u8, |d, (a, b)| d | (a ^ b));
    if difference != 0 { return None; }
    let bytes = i32::from_be_bytes(h[37..].try_into().ok()?);
    // DataInputStream.readBoolean accepted any non-zero byte.
    (0..=UTF8).contains(&bytes).then_some((bytes, h[36] != 0))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn independent_members_and_wire_replacement() {
        let prefix = 0x52435731_00000007;
        assert_eq!(select(prefix, false, true), Some(Read::Wire(7)));
        assert_eq!(select(prefix, true, false), None);
        let pair = 0x52434e32_00000020;
        assert_eq!(select(pair, true, false), Some(Read::Projected(32)));
        assert_eq!(select(pair, true, true), Some(Read::Canonical(32)));
        assert_eq!(select(0x1f8b0800_00000000, false, true), None);
        assert_eq!(select(0x1f8b0800_00000000, true, false), Some(Read::Legacy));
        assert_eq!(frame(32, 44, None), Some([0x52434e32, 0, 84]));
        assert_eq!(frame(7, 84, Some(pair)), Some([0x52435731, 0, 99]));
        assert_eq!(frame(3, 99, Some(prefix)), Some([0x52435731, 15, 95]));
        assert_eq!(frame(3, 14, Some(prefix)), None);
    }

    #[test]
    fn every_bound_precedes_allocation() {
        assert_eq!((WIRE, MEMBER, FILE), (98432, 987177, 1974362));
        for n in [0, -1, WIRE + 1, i32::MAX] {
            assert_eq!(wire(0x52435731_00000000 | i64::from(n as u32)), None);
            assert_eq!(frame(n, 1, Some(0)), None);
        }
        for n in [0, -1, MEMBER + 1, i32::MAX] {
            assert_eq!(select(0x52434e32_00000000 | i64::from(n as u32), false, false), None);
        }
        assert_eq!(frame(WIRE, FILE - WIRE - 8, Some(0)), Some([RCW1, 0, FILE]));
        assert_eq!(frame(WIRE, FILE - WIRE - 7, Some(0)), None);
        assert_eq!(frame(i32::MAX, 1, None), None);
    }

    #[test]
    fn legacy_header_is_big_endian_and_bound_to_the_expected_signature() {
        let signature = [0x14; 32];
        let mut h = header(&signature, false, UTF8).unwrap();
        assert_eq!(&h[..4], &[0, 0, 0, 1]);
        assert_eq!(&h[36..], &[0, 0, 15, 0, 0]);
        h[36] = 255;
        assert_eq!(inspect(&h, &signature), Some((UTF8, true)));
        for i in 0..36 {
            h[i] ^= 1;
            assert_eq!(inspect(&h, &signature), None);
            h[i] ^= 1;
        }
        h[40] = 1;
        assert_eq!(inspect(&h, &signature), None);
        assert_eq!(header(&signature, true, UTF8 + 1), None);
        assert_eq!(inspect(&header(&signature, false, 0).unwrap(), &signature), Some((0, false)));
    }
}
