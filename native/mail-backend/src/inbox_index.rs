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

fn plan(
    old_ids: &[i64],
    old_slots: &[i32],
    ids: &[i64],
    slots: &mut [i32],
    previous: &mut [i32],
) -> Option<i32> {
    if previous.len() != ids.len()
        || !slots.len().is_power_of_two()
        || !old_slots.len().is_power_of_two()
        || slots.len() <= ids.len()
    {
        return None;
    }
    let mut count = 0;
    for (position, &id) in ids.iter().enumerate() {
        // The adapter has already supplied the previous banner/footer position.
        if previous[position] != i32::MIN {
            continue;
        }
        previous[position] = lookup(old_ids, old_slots, id)?.1 - 1;
        let (slot, entry) = lookup(ids, slots, id)?;
        if entry == 0 {
            count += 1;
        }
        slots[slot] = position as i32 + 1;
    }
    Some(count)
}

#[no_mangle]
pub unsafe extern "C" fn mail_inbox_index_v1(
    old_ids: *const i64,
    old_len: usize,
    old_slots: *const i32,
    old_cap: usize,
    ids: *const i64,
    len: usize,
    slots: *mut i32,
    cap: usize,
    previous: *mut i32,
) -> i32 {
    if old_ids.is_null()
        || old_slots.is_null()
        || ids.is_null()
        || slots.is_null()
        || previous.is_null()
        || len > i32::MAX as usize
        || old_len > i32::MAX as usize
    {
        return -1;
    }
    // The JNI adapter owns each primitive array and supplies its actual length.
    unsafe {
        plan(
            core::slice::from_raw_parts(old_ids, old_len),
            core::slice::from_raw_parts(old_slots, old_cap),
            core::slice::from_raw_parts(ids, len),
            core::slice::from_raw_parts_mut(slots, cap),
            core::slice::from_raw_parts_mut(previous, len),
        )
        .unwrap_or(-1)
    }
}

#[cfg(test)]
mod tests {
    use super::plan;

    #[test]
    fn full_ids_remain_distinct_through_collisions_and_last_duplicate_wins() {
        // These two different IDs have the same Long.hashCode. The second copy
        // of zero is authoritative; the two non-message rows retain their own candidates.
        let second = (1_i64 << 32) | 1;
        let old = [0, second, 0, 0, 0];
        let mut slots = [0; 8];
        let mut previous = [i32::MIN, i32::MIN, i32::MIN, -1, -1];
        assert_eq!(plan(&[], &[0], &old, &mut slots, &mut previous), Some(2));
        let mut matches = [i32::MIN, 3, i32::MIN, i32::MIN, 4];
        assert_eq!(
            plan(
                &old,
                &slots,
                &[second, 0, -1, 0, 0],
                &mut [0; 8],
                &mut matches
            ),
            Some(3)
        );
        assert_eq!(matches, [1, 3, -1, 2, 4]);
    }
}
