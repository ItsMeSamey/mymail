//! Contextual Inbox selection. Android supplies committed rows and current account capabilities.
//! Row identity comparisons are exact. The list diff supplies the live comparison, while restored
//! rows carry their saved and current database IDs, UIDVALIDITYs and thread roots.
const ROW: usize = 3;
const PROOF: usize = 6;
const PRESENT: i64 = 1;
const SELECTED: i64 = 2;
const TARGET: i64 = 4;
const SAME_REFERENCE: i64 = 8;

#[derive(Clone, Copy)]
pub(crate) enum Change { Keep, Toggle, Add, Remove, All, Restore }

impl Change {
    fn decode(value: i32) -> Option<Self> {
        Some(match value {
            0 => Self::Keep, 1 => Self::Toggle, 2 => Self::Add, 3 => Self::Remove,
            4 => Self::All, 5 => Self::Restore, _ => return None,
        })
    }
}

/// Input triples are unique ID, thread size and relation to the previous selection.
/// Compact the result into the same storage: affected message count followed by surviving IDs.
pub(crate) fn reduce(change: Change, grouped: bool, previous_grouped: bool, rows: &mut [i64], proof: &[i64]) -> Option<usize> {
    let size = rows.len().checked_sub(1)?;
    if size % ROW != 0 { return None; }
    if matches!(change, Change::Restore) && proof.len() != (size / ROW).checked_mul(PROOF)? {
        return None;
    }
    let mut count = 0_i32;
    let mut end = 1;
    if grouped == previous_grouped {
        for i in 0..size / ROW {
            let offset = 1 + i * ROW;
            let (id, thread_count, flags) = (rows[offset], rows[offset + 1], rows[offset + 2]);
            if flags & PRESENT == 0 { continue; }
            let selected = flags & SELECTED != 0;
            let target = flags & TARGET != 0;
            let include = match change {
                Change::Keep => selected,
                Change::Toggle => selected != target,
                Change::Add => selected || target,
                Change::Remove => selected && !target,
                Change::All => true,
                Change::Restore => {
                    let identity = &proof[i * PROOF..][..PROOF];
                    flags & SAME_REFERENCE != 0 && identity[0] == identity[1] &&
                        identity[2] == identity[3] && (!grouped || identity[4] == identity[5])
                }
            };
            if include {
                count = count.saturating_add(if grouped { thread_count.clamp(1, i32::MAX as i64) as i32 } else { 1 });
                rows[end] = id;
                end += 1;
            }
        }
    }
    rows[0] = count as i64;
    Some(end)
}

// Input row facts. Bits 32..63 are a request-local unique account index, never a hash.
const READ: u64 = 1;
const STAR: u64 = 2;
const THREAD: u64 = 4;
const DRAFT: u64 = 8;
const QUEUED: u64 = 16;
const MOVE_CAP: u64 = 32;
const COPY_CAP: u64 = 64;
const ARCHIVE_CAP: u64 = 128;
const SPAM_CAP: u64 = 256;

// Current folder context.
const SINGLE: u32 = 1;
const OUTBOX: u32 = 2;
const ARCHIVE: u32 = 4;
const SPAM: u32 = 8;
const GROUPED: u32 = 16;

const DELETE: i32 = 1;
const SELECT_ALL: i32 = 2;
const MARK_READ: i32 = 4;
const MARK_UNREAD: i32 = 8;
const FLAG: i32 = 16;
const UNFLAG: i32 = 32;
const OPEN_PLAIN: i32 = 64;
const MOVE: i32 = 128;
const COPY: i32 = 256;
const FILE_ARCHIVE: i32 = 512;
const FILE_SPAM: i32 = 1024;
const TO_DRAFTS: i32 = 2048;

pub(crate) fn toolbar(scope: u32, available: usize, rows: &[u64]) -> i32 {
    let Some(&first) = rows.first() else { return 0 };
    let mut actions = DELETE;
    if rows.len() < available { actions |= SELECT_ALL; }
    if scope & OUTBOX != 0 {
        return command_mask(actions | TO_DRAFTS);
    }
    let mut all = first;
    let mut any = first;
    let mut same_owner = true;
    for &row in &rows[1..] {
        all &= row;
        any |= row;
        same_owner &= row >> 32 == first >> 32;
    }
    actions |= if all & READ == 0 { MARK_READ } else { MARK_UNREAD };
    actions |= if all & STAR == 0 { FLAG } else { UNFLAG };
    let thread = scope & GROUPED != 0 && first & THREAD != 0;
    if rows.len() == 1 && first & DRAFT == 0 && !thread { actions |= OPEN_PLAIN; }
    if same_owner && any & QUEUED == 0 {
        if first & MOVE_CAP != 0 { actions |= MOVE; }
        if first & COPY_CAP != 0 { actions |= COPY; }
    }
    if scope & SINGLE == 0 || (same_owner && first & MOVE_CAP != 0) {
        if scope & ARCHIVE == 0 && any & ARCHIVE_CAP != 0 { actions |= FILE_ARCHIVE; }
        if scope & SPAM == 0 && any & SPAM_CAP != 0 { actions |= FILE_SPAM; }
    }
    command_mask(actions)
}

// Bits 0..11 enable commands. Bits 12..23 mark the commands which finish contextual selection.
fn command_mask(actions: i32) -> i32 {
    let finishing = actions & (DELETE | OPEN_PLAIN | MOVE | COPY | FILE_ARCHIVE | FILE_SPAM | TO_DRAFTS);
    actions | (finishing << 12)
}

/// # Safety
/// `rows` is exclusive and contains `words` aligned live i64s. A nonempty proof is readable,
/// aligned and disjoint from rows for the duration of the call.
#[no_mangle]
pub unsafe extern "C" fn mail_inbox_selection_v1(
    change: i32, grouped: bool, previous_grouped: bool, rows: *mut i64, words: usize,
    proof: *const i64, proof_words: usize,
) -> usize {
    let Some(change) = Change::decode(change) else { return 0 };
    if rows.is_null() || words > isize::MAX as usize / 8 || proof_words > isize::MAX as usize / 8 { return 0; }
    let proof = if proof_words == 0 { &[] } else {
        if proof.is_null() { return 0; }
        unsafe { core::slice::from_raw_parts(proof, proof_words) }
    };
    let rows = unsafe { core::slice::from_raw_parts_mut(rows, words) };
    reduce(change, grouped, previous_grouped, rows, proof).unwrap_or(0)
}

/// # Safety
/// `rows` contains `selected` readable aligned u64s, or is null when empty.
#[no_mangle]
pub unsafe extern "C" fn mail_inbox_toolbar_v1(scope: u32, available: usize, rows: *const u64, selected: usize) -> i32 {
    if selected == 0 || rows.is_null() || selected > isize::MAX as usize / 8 { return 0; }
    toolbar(scope, available, unsafe { core::slice::from_raw_parts(rows, selected) })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn selection_events_retain_only_live_rows_and_use_committed_grouping() {
        let input = [0, 71, 3, PRESENT | SELECTED, 15, 0, PRESENT | TARGET, 10, 8, SELECTED];
        for (event, expected) in [
            (Change::Keep, &[3, 71][..]), (Change::Toggle, &[4, 71, 15]),
            (Change::Add, &[4, 71, 15]), (Change::Remove, &[3, 71]), (Change::All, &[4, 71, 15]),
        ] {
            let mut rows = input;
            let end = reduce(event, true, true, &mut rows, &[]).unwrap();
            assert_eq!(&rows[..end], expected);
        }
        for event in [Change::Toggle, Change::Remove] {
            let mut rows = [0, 71, 4, PRESENT | SELECTED | TARGET];
            assert_eq!(reduce(event, true, true, &mut rows, &[]), Some(1));
            assert_eq!(rows[0], 0);
        }
        let mut rows = input;
        assert_eq!(reduce(Change::Keep, true, false, &mut rows, &[]), Some(1));
        assert_eq!(rows[0], 0);
    }

    #[test]
    fn restored_row_requires_exact_epoch_reference_database_and_group_root() {
        for grouped in [false, true] {
            let mut original = [0, 91, 3, PRESENT | SAME_REFERENCE];
            let base = [7, 7, 18, 18, 42, 42];
            assert_eq!(reduce(Change::Restore, grouped, grouped, &mut original, &base), Some(2));
            assert_eq!(original[..2], [if grouped {3} else {1}, 91]);
            for index in [1, 3, 5] {
                let mut proof = base;
                proof[index] += 1;
                let mut rows = [0, 91, 3, PRESENT | SAME_REFERENCE];
                let keep = !grouped && index == 5;
                assert_eq!(reduce(Change::Restore, grouped, grouped, &mut rows, &proof), Some(if keep {2} else {1}));
            }
            let mut rows = [0, 91, 9, PRESENT];
            assert_eq!(reduce(Change::Restore, grouped, grouped, &mut rows, &base), Some(1));
            assert_eq!(reduce(Change::Restore, grouped, grouped, &mut rows, &[]), None);
        }
    }

    #[test]
    fn single_row_gestures_have_one_direction_and_ignore_unrelated_refile_facts() {
        for mark in [0, READ, STAR, READ | STAR] {
            for rest in [0, QUEUED, THREAD, DRAFT, MOVE_CAP | SPAM_CAP | COPY_CAP] {
                let row = [mark | rest];
                let toggles = MARK_READ | MARK_UNREAD | FLAG | UNFLAG;
                let offered = toolbar(SINGLE, 1, &row);
                let read = if mark & READ == 0 { MARK_READ } else { MARK_UNREAD };
                let star = if mark & STAR == 0 { FLAG } else { UNFLAG };
                assert_eq!(offered & (DELETE | toggles), DELETE | read | star);
                assert_eq!(toolbar(SINGLE | OUTBOX, 1, &row) & (DELETE | toggles), DELETE);
            }
        }
    }

    #[test]
    fn toolbar_applies_account_folder_and_row_scope_to_every_command() {
        let caps = MOVE_CAP | COPY_CAP | ARCHIVE_CAP | SPAM_CAP;
        let all = (1 << 12) - 1;
        let single = DELETE | MARK_READ | FLAG | OPEN_PLAIN | MOVE | COPY | FILE_ARCHIVE | FILE_SPAM;
        assert_eq!(toolbar(SINGLE, 1, &[caps]) & all, single);
        let mask = toolbar(SINGLE, 8, &[caps | READ | STAR]);
        assert_eq!(mask & all, single ^ MARK_READ ^ MARK_UNREAD ^ FLAG ^ UNFLAG ^ SELECT_ALL);
        assert_eq!(mask >> 12, DELETE | OPEN_PLAIN | MOVE | COPY | FILE_ARCHIVE | FILE_SPAM);
        assert_eq!(toolbar(SINGLE | OUTBOX, 2, &[caps]) & all, DELETE | SELECT_ALL | TO_DRAFTS);
        assert_eq!(toolbar(SINGLE | ARCHIVE | SPAM, 1, &[caps | DRAFT]) & (FILE_ARCHIVE | FILE_SPAM | OPEN_PLAIN), 0);
        assert_eq!(toolbar(SINGLE | GROUPED, 1, &[caps | THREAD]) & OPEN_PLAIN, 0);
        assert_ne!(toolbar(SINGLE, 1, &[caps | THREAD]) & OPEN_PLAIN, 0);
        assert_eq!(toolbar(0, 2, &[caps, caps | QUEUED]) & (MOVE | COPY | OPEN_PLAIN), 0);
        assert_eq!(toolbar(0, 2, &[READ | STAR, (1 << 32) | caps]) & all,
            DELETE | MARK_READ | FLAG | FILE_ARCHIVE | FILE_SPAM);
        assert_eq!(toolbar(SINGLE, 2, &[ARCHIVE_CAP]) & (MOVE | COPY | FILE_ARCHIVE), 0);
        assert_eq!(toolbar(0, 1, &[]), 0);
    }
}
