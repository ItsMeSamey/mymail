//! Historical SQLite IDs embedded in the app's UUIDv8 identifiers.
//! The two words use UUID network bit order, independent of platform endianness.

const RANGE: u64 = 0xd3ad_c0d3;
const FIXED: u64 = 0x8000;
const LOWER_MASK: u64 = 0x0000_ffff_ffff_ffff;
const UPPER_SHIFT_IN_ROW: u32 = 48;
const UPPER_SHIFT_IN_UUID: u32 = 16;

/// Fixed construction plan for a host UUID value. No per-ID payload has to
/// cross the runtime boundary on forward encoding. Only the eight historical
/// entity tags are admitted, not arbitrary JVM integers.
pub fn plan(tag: u16) -> Option<[i64; 5]> {
    if !(0x8000..=0x8700).contains(&tag) || tag & 0x00ff != 0 { return None; }
    Some([
        ((RANGE << 32) | u64::from(tag)) as i64,
        (FIXED << UPPER_SHIFT_IN_ROW) as i64,
        LOWER_MASK as i64,
        UPPER_SHIFT_IN_ROW.into(),
        UPPER_SHIFT_IN_UUID.into(),
    ])
}

pub fn decode(upper: i64, lower: i64) -> i64 {
    // No marker gate in this historical method: preserve all 64 decoded
    // bits, including a sign bit supplied by unrelated UUIDv8 or UUIDv4 data.
    let high = ((upper as u64) >> UPPER_SHIFT_IN_UUID) & 0xffff;
    ((high << UPPER_SHIFT_IN_ROW) | ((lower as u64) & LOWER_MASK)) as i64
}

pub fn is_legacy(upper: i64, lower: i64) -> bool {
    ((upper as u64) >> 32) == RANGE && ((lower as u64) >> UPPER_SHIFT_IN_ROW) == FIXED
}

#[cfg(test)]
mod tests {
    use super::*;

    fn encode(id: i64, tag: u16) -> (i64, i64) {
        let [upper, lower, mask, shift_from, shift_to] = plan(tag).unwrap();
        (upper | ((id >> shift_from) << shift_to), lower | (id & mask))
    }

    #[test]
    fn uuidv8_words_match_existing_disk_identity() {
        for entity in 0..8u16 {
            let tag = 0x8000 | (entity << 8);
            let (upper, lower) = encode(0x1234_beef_dead_5678, tag);
            assert_eq!(upper as u64, 0xd3adc0d3_1234_8000 | u64::from(entity) << 8);
            assert_eq!(lower as u64, 0x8000_beef_dead_5678);
            assert_eq!(decode(upper, lower), 0x1234_beef_dead_5678);
            assert!(is_legacy(upper, lower));
        }
        assert_eq!(plan(0x7f00), None);
        assert_eq!(plan(0x8001), None);
        assert_eq!(plan(0x8800), None);
        for id in [0, 1, (1 << 48) - 1, 1 << 48, i64::MAX] {
            let (upper, lower) = encode(id, 0x8000);
            assert_eq!(decode(upper, lower), id);
        }
    }

    #[test]
    fn classification_ignores_type_and_decode_ignores_markers() {
        let foreign_tag = 0xd3adc0d3_8000_0001u64 as i64;
        let legacy_lower = 0x8000_0000_0000_0000u64 as i64;
        assert!(is_legacy(foreign_tag, legacy_lower));
        assert_eq!(decode(foreign_tag, legacy_lower), i64::MIN);
        assert!(!is_legacy(foreign_tag ^ (1i64 << 63), legacy_lower));
        assert!(!is_legacy(foreign_tag, legacy_lower ^ (1i64 << 48)));
        assert_eq!(decode(-1, -1), -1);
        assert_eq!(decode(0x1234_5678_0123_ffff, 1), 0x0123_0000_0000_0001);
    }
}
