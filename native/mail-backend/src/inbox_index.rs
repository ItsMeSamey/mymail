//! Build a mailbox row index and match old positions in a single pass.
//! Slots are one-based row positions; every lookup compares the complete i64 ID.
//! The adapter subsequently proves the account, folder, UID, database identity and epoch.

fn lookup(ids: &[i64], slots: &[i32], id: i64) -> Option<(usize, i32)> {
    let mask = slots.len().checked_sub(1)?;
    let folded = (id ^ (id >> 32)) as u32;
    let mut slot = (folded ^ (folded >> 16)) as usize & mask;
    for _ in 0..slots.len() {
        let entry = slots[slot];
        if entry == 0 {
            return Some((slot, 0));
        }
        let position = usize::try_from(entry).ok()?.checked_sub(1)?;
        if *ids.get(position)? == id {
            return Some((slot, entry));
        }
        slot = (slot + 1) & mask;
    }
    None
}

// Android list view types. A message ID may equal either decoration's stable ID;
// the row kind, never that ID, separates their identity domains.
const MESSAGE: i32 = 0;
const FOOTER: i32 = 1;
const BANNER: i32 = 2;
const TRAILER: usize = 3;

/// Build one immutable publication from a fresh zeroed index. The last three
/// words hold the first footer, first banner and a flag for aligned reuse.
/// `previous` arrives as row kinds and leaves as candidate old positions.
/// A failed publication must be discarded in full, including scratch arrays.
pub fn publish(
    old_ids: &[i64],
    old_index: &[i32],
    ids: &[i64],
    index: &mut [i32],
    previous: &mut [i32],
) -> Option<i32> {
    let (old_slots, old) = old_index.split_at(old_index.len().checked_sub(TRAILER)?);
    let cap = index.len().checked_sub(TRAILER)?;
    let (slots, summary) = index.split_at_mut(cap);
    if previous.len() != ids.len()
        || ids.len() > i32::MAX as usize
        || old_ids.len() > i32::MAX as usize
        || !slots.len().is_power_of_two()
        || !old_slots.len().is_power_of_two()
        || slots.len() <= ids.len()
        || old_slots.len() <= old_ids.len()
        || old[..2].iter().any(|&p| p < -1 || p >= old_ids.len() as i32)
    {
        return None;
    }
    summary.copy_from_slice(&[-1, -1, 1]);
    let mut count = 0;
    for (position, &id) in ids.iter().enumerate() {
        previous[position] = match previous[position] {
            MESSAGE => {
                let prior = lookup(old_ids, old_slots, id)?.1 - 1;
                let (slot, entry) = lookup(ids, slots, id)?;
                if entry == 0 {
                    count += 1;
                } else {
                    summary[2] = 0;
                }
                slots[slot] = position as i32 + 1;
                prior
            }
            kind @ (FOOTER | BANNER) => {
                let key = (kind - 1) as usize;
                if summary[key] < 0 {
                    summary[key] = position as i32;
                } else {
                    summary[2] = 0;
                }
                old[key]
            }
            _ => return None,
        };
    }
    Some(count)
}

#[cfg(test)]
mod tests {
    use super::*;

    const EMPTY: &[i32] = &[0, -1, -1, 1];

    #[test]
    fn full_ids_remain_distinct_through_collisions_and_last_duplicate_wins() {
        let second = (1_i64 << 32) | 1;
        let old = [0, second, 0, -1, 1];
        let mut slots = [0; 11];
        let mut previous = [MESSAGE, MESSAGE, MESSAGE, BANNER, FOOTER];
        assert_eq!(publish(&[], EMPTY, &old, &mut slots, &mut previous), Some(2));
        assert_eq!(previous, [-1; 5]);
        assert_eq!(slots[8..], [4, 3, 0]);
        let mut matches = [MESSAGE, BANNER, MESSAGE, MESSAGE, FOOTER];
        let mut next = [0; 11];
        assert_eq!(publish(&old, &slots, &[second, -1, -1, 0, 1], &mut next, &mut matches), Some(3));
        assert_eq!(matches, [1, 3, -1, 2, 4]);
        assert_eq!(next[8..], [4, 1, 1]);
    }

    #[test]
    fn repeated_decorations_use_the_first_occurrence_and_disable_aligned_reuse() {
        let old = [1, -1, 1, -1, 1, -1];
        let mut slots = [0; 11];
        let mut kinds = [MESSAGE, MESSAGE, FOOTER, BANNER, FOOTER, BANNER];
        assert_eq!(publish(&[], EMPTY, &old, &mut slots, &mut kinds), Some(2));
        assert_eq!(slots[8..], [2, 3, 0]);
        let mut current = [BANNER, MESSAGE, MESSAGE, FOOTER];
        assert_eq!(publish(&old, &slots, &[-1, -1, 1, 1], &mut [0; 11], &mut current), Some(2));
        assert_eq!(current, [3, 1, 0, 2]);
        assert_eq!(publish(&[], EMPTY, &[0], &mut [0; 5], &mut [3]), None);
        assert_eq!(publish(&[], &[0], &[0], &mut [0; 5], &mut [MESSAGE]), None);
    }
}
