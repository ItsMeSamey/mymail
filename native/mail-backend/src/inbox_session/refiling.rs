//! Folder-picker completion and dispatch planning. A receipt only groups
//! already validated message references. It never resolves or authorizes a
//! folder, account, provider command, or database write.
use alloc::vec::Vec;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(i32)]
pub enum PickerReply { Ignore, Consume, Dispatch }

pub fn picker_reply(matches: bool, destination: Option<i64>) -> PickerReply {
    if !matches { PickerReply::Ignore }
    else if destination.is_some_and(|id| id > 0) { PickerReply::Dispatch }
    else { PickerReply::Consume }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(u32)]
pub enum Dispatch { Copy, CopyThreads, Move, MoveThreads }

impl Dispatch {
    pub fn of(operation: i32, grouped: bool) -> Option<Self> {
        Some(match (operation, grouped) {
            (0, false) => Self::Copy,
            (0, true) => Self::CopyThreads,
            (1, false) => Self::Move,
            (1, true) => Self::MoveThreads,
            _ => return None,
        })
    }
}

/// Input is source folder IDs in caller order (full signed i64). Output
/// contains only row ordinals, retaining first-seen folder order and original
/// order within each folder. The high word at a batch start is its exclusive
/// end; other high words are zero. A destination match never emits a row.
pub fn partition(folders: &mut [i64], destination: i64) -> Option<usize> {
    let n = folders.len();
    if n > i32::MAX as usize { return None; }
    let Some(&first) = folders.first() else { return Some(0) };
    if folders.iter().all(|&folder| folder == first) {
        if first == destination { return Some(0); }
        // Normal single-folder invocation needs no scratch allocation or sort.
        for (i, word) in folders.iter_mut().enumerate() { *word = i as i64; }
        folders[0] = (n as i64) << 32;
        return Some(n);
    }

    let mut order = Vec::new();
    order.try_reserve_exact(n).ok()?;
    order.extend(folders.iter().enumerate().filter_map(|(i, &folder)| {
        (folder != destination).then_some(i as u64)
    }));
    order.sort_unstable_by_key(|&i| (folders[i as usize], i));
    let mut start = 0;
    while start < order.len() {
        let first_source = folders[order[start] as usize];
        let mut end = start + 1;
        while end < order.len() && folders[order[end] as usize] == first_source { end += 1; }
        let group = order[start] << 32; // least original row in this source
        for index in &mut order[start..end] { *index |= group; }
        start = end;
    }
    // Once ranked, never read a folder ID again, including after overwriting
    // the source array. Sorting the rank yields stable, distinct ordinals.
    order.sort_unstable();
    let mut start = 0;
    while start < order.len() {
        let group = order[start] >> 32;
        let mut end = start + 1;
        while end < order.len() && order[end] >> 32 == group { end += 1; }
        for i in start..end { folders[i] = i64::from(order[i] as u32); }
        folders[start] |= (end as i64) << 32;
        start = end;
    }
    Some(order.len())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn picker_consumes_its_own_cancel_without_taking_another_request() {
        for value in [None, Some(i64::MIN), Some(0), Some(8)] {
            assert_eq!(picker_reply(false, value), PickerReply::Ignore);
        }
        assert_eq!(picker_reply(true, None), PickerReply::Consume);
        assert_eq!(picker_reply(true, Some(-5)), PickerReply::Consume);
        assert_eq!(picker_reply(true, Some(0)), PickerReply::Consume);
        assert_eq!(picker_reply(true, Some(i64::MAX)), PickerReply::Dispatch);
        assert_eq!(Dispatch::of(0, true), Some(Dispatch::CopyThreads));
        assert_eq!(Dispatch::of(1, true), Some(Dispatch::MoveThreads));
        assert_eq!(Dispatch::of(9, true), None);
    }

    #[test]
    fn routes_full_ids_in_first_seen_order_and_drops_self_moves() {
        let wide = (1 << 42) + 4;
        let mut sources = [wide, 7, wide, 4, 7, i64::MIN, 4];
        assert_eq!(partition(&mut sources, 7), Some(5));
        assert_eq!(&sources[..5], &[2 << 32, 2, (4 << 32) | 3, 6, (5 << 32) | 5]);
        let mut flat = [i64::MAX, i64::MAX, i64::MAX];
        assert_eq!(partition(&mut flat, i64::MAX), Some(0));
        assert_eq!(partition(&mut flat, 4), Some(3));
        assert_eq!(flat, [3 << 32, 1, 2]);
    }
}
