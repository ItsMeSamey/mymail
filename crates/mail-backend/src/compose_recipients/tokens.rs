//! Android recipient chips. All positions count UTF-16 code units; the platform
//! retains the text, spans, actual token objects and their serialization.
fn pair(start: i32, end: i32) -> i64 {
    (i64::from(start) << 32) | i64::from(end as u32)
}

/// The right edge is open-ended when all chips precede the caret. The host
/// clips it against the live editor length; typing in that tail needs no JNI.
pub fn candidate(bounds: &[i64], cursor: i32, replacement_end: i32) -> i64 {
    let mut left = 0;
    let mut right = i32::MAX;
    for &word in bounds {
        let start = (word >> 32) as i32;
        let end = word as i32;
        if replacement_end >= 0 {
            // Replacing any part of a chip delegates to legacy separator handling.
            if start < replacement_end && cursor < end {
                return -1;
            }
        } else if cursor <= end {
            right = right.min(start);
        }
        if end <= cursor {
            left = left.max(end);
        }
    }
    if replacement_end >= 0 {
        pair(left, cursor)
    } else if right < left {
        // Includes a caret exactly at the end of an existing chip.
        pair(cursor, cursor)
    } else {
        pair(left, right)
    }
}

/// Input: signed start and original span ordinal. The sign bit of the low
/// word excludes a non-serializable token without misaligning its ranges.
/// Sorting the pair preserves Android's enumeration order for equal starts.
pub fn saved_order(keys: &mut [i64]) -> Option<i32> {
    let mut count = 0;
    for index in 0..keys.len() {
        let key = keys[index];
        let ordinal = key as i32;
        if (ordinal & i32::MAX) as usize != index {
            return None;
        }
        if ordinal >= 0 {
            keys[count] = key;
            count += 1;
        }
    }
    keys[..count].sort_unstable();
    i32::try_from(count).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exact_edges_unsorted_chips_and_raw_utf16_tails() {
        let chips = [pair(8, 11), pair(0, 4)];
        for (caret, left, right) in [
            (-1, 0, 0), (0, 0, 0), (3, 0, 0), (4, 4, 4), (5, 4, 8),
            (8, 4, 8), (9, 4, 8), (11, 11, 11), (12, 11, i32::MAX),
        ] {
            assert_eq!(candidate(&chips, caret, -1), pair(left, right));
        }
        assert_eq!(candidate(&chips, 4, 8), pair(4, 4));
        assert_eq!(candidate(&chips, 6, 9), -1);
        assert_eq!(candidate(&chips, 9, 9), -1);
        assert_eq!(candidate(&chips, 14, 14), pair(11, 14));
    }

    #[test]
    fn stable_saved_offsets_filter_without_rebinding() {
        let mut keys = [pair(8, 0), pair(0, i32::MIN | 1), pair(0, 2), pair(8, 3), pair(-1, 4)];
        assert_eq!(saved_order(&mut keys), Some(4));
        assert_eq!(keys[..4], [pair(-1, 4), pair(0, 2), pair(8, 0), pair(8, 3)]);
        assert_eq!(saved_order(&mut [pair(1, 7)]), None);
        assert_eq!(saved_order(&mut []), Some(0));
    }
}
