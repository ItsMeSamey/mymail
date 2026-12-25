//! Download planning on an ordered snapshot of server and local message flags.
use core::slice;

pub mod checkpoint;

const LOCAL_PRESENT: u8 = 1;
const LOCAL_DELETED: u8 = 2;
const LOCAL_DOWNLOADED: u8 = 4;
const REMOTE_DELETED: u8 = 8;
const REMOTE_PARTIAL: u8 = 16;
const REMOTE_FULL: u8 = 32;

/// One local snapshot per requested UID. A row is [UIDVALIDITY:32,
/// missing:1, local:5, provider:5], using SEEN, FLAGGED, ANSWERED,
/// FORWARDED and DELETED in ascending bit order. Validate the entire page
/// before producing any target. -1 means no write; zero can clear all flags.
pub fn flag_page(rows: &mut [i64], generation: i64, writable: i32, delete: bool) -> Option<bool> {
    if !(1..=128).contains(&rows.len()) || !(1..=i64::from(u32::MAX)).contains(&generation)
        || !(0..=31).contains(&writable)
        || rows.iter().any(|&row| row >> 11 != generation || ((row >> 5) & 63) > 32)
    {
        return None;
    }
    let mut dirty = false;
    for row in rows {
        let local = (*row >> 5) & 63;
        let remote = *row & 31;
        let delta = if local >= 16 { 0 } // local tombstone or no matching message
            else if remote & 16 != 0 { if delete { 16 } else { 0 } }
            else { (local ^ remote) & i64::from(writable) & 15 };
        *row = if delta == 0 { -1 } else { local ^ delta };
        dirty |= delta != 0;
    }
    Some(dirty)
}

#[cfg(test)]
mod flag_tests {
    use super::flag_page;

    #[test]
    fn reject_the_whole_page_before_materializing_any_write() {
        for invalid in [0, -1, 8 << 11, (7 << 11) | (33 << 5)] {
            let mut rows = [(7 << 11) | 1, invalid];
            let before = rows;
            assert_eq!(flag_page(&mut rows, 7, 15, true), None);
            assert_eq!(rows, before);
        }
        let mut rows = [(7 << 11) | 1024 | 31, (7 << 11) | 32];
        assert_eq!(flag_page(&mut rows, 7, 15, true), Some(true));
        assert_eq!(rows, [-1, 0]);
        assert_eq!(flag_page(&mut [1 << 11; 129], 1, 0, false), None);
    }

    #[test]
    fn configured_bits_only_and_reapplying_is_a_noop() {
        for mask in 0..16 {
            for key in 0i64..1024 {
                let (local, remote) = (key >> 5, key & 31);
                for delete in [false, true] {
                    let mut row = [(1 << 11) | key];
                    let expected = if local >= 16 { local }
                        else if remote >= 16 { local | if delete { 16 } else { 0 } }
                        else { (local & !i64::from(mask)) | (remote & i64::from(mask)) };
                    assert_eq!(flag_page(&mut row, 1, mask, delete), Some(expected != local));
                    assert_eq!(row[0], if expected == local { -1 } else { expected });
                    row[0] = (1 << 11) | (expected << 5) | remote;
                    assert_eq!(flag_page(&mut row, 1, mask, delete), Some(false));
                    assert_eq!(row[0], -1);
                }
            }
        }
    }
}

/// Table for the serial fetch adapters. One copy per process, not one JNI
/// crossing per callback. Rows use the low three fact bits in argument order.
pub fn poll_actions() -> [u8; 24] {
    core::array::from_fn(|index| {
        let (a, b, c) = (index & 1 != 0, index & 2 != 0, index & 4 != 0);
        match index / 8 {
            0 => envelope(a, b, c) as u8,
            1 => saved(a, b, c),
            _ => u8::from(pop_complete(a, b, c)),
        }
    })
}

#[repr(u8)]
enum Envelope { Skip, Small, Large }

fn envelope(deleted: bool, before_cutoff: bool, oversized: bool) -> Envelope {
    if deleted || before_cutoff { Envelope::Skip }
    else if oversized { Envelope::Large }
    else { Envelope::Small }
}

/// Repeated FETCH responses still notify but do not advance the counters.
/// POP3 counts unread saves, whereas IMAP counts first successful saves.
fn saved(pop3: bool, first: bool, seen: bool) -> u8 {
    const ADVANCE: u8 = 1;
    const COUNT_NEW: u8 = 2;
    if !first { 0 } else if pop3 && seen { ADVANCE } else { ADVANCE | COUNT_NEW }
}

fn pop_complete(retr: bool, unlimited: bool, below_limit: bool) -> bool {
    retr || unlimited || below_limit
}

#[cfg(test)]
mod poll_tests {
    use super::poll_actions;
    #[test]
    fn envelope_progress_and_retr_table() {
        let table = poll_actions();
        assert_eq!(&table[..8], &[1, 0, 0, 0, 2, 0, 0, 0]);
        assert_eq!(&table[8..16], &[0, 0, 3, 3, 0, 0, 3, 1]);
        assert_eq!(&table[16..], &[0, 1, 1, 1, 1, 1, 1, 1]);
    }
}

#[repr(u8)]
#[derive(Clone, Copy, PartialEq, Debug)]
enum Action {
    Skip,
    Fetch,
    RefreshFlags,
    SavePartial,
    SaveFull,
}

fn classify(pop3: bool, flags: u8) -> Action {
    if flags & REMOTE_DELETED != 0 {
        Action::RefreshFlags
    } else if flags & LOCAL_PRESENT == 0 {
        match (pop3, flags & REMOTE_FULL != 0, flags & REMOTE_PARTIAL != 0) {
            (true, true, _) => Action::SaveFull,
            (true, false, true) => Action::SavePartial,
            _ => Action::Fetch,
        }
    } else if flags & LOCAL_DELETED != 0 {
        Action::Skip
    } else if flags & LOCAL_DOWNLOADED != 0 {
        Action::RefreshFlags
    } else {
        Action::Fetch
    }
}

/// Replace each row by its action without allocating or retaining caller state.
///
/// # Safety
/// For nonzero count, rows must identify count exclusively writable bytes.
#[no_mangle]
pub unsafe extern "C" fn mail_download_actions_v1(pop3: bool, rows: *mut u8, count: usize) {
    if count == 0 { return; }
    // SAFETY: the caller pins exactly this many bytes for the duration of this call.
    for row in unsafe { slice::from_raw_parts_mut(rows, count) } {
        *row = classify(pop3, *row) as u8;
    }
}

/// Sort (unsigned IMAP UID, original position) pairs with newest UID first.
/// The original position breaks ties, preserving the server's order.
///
/// # Safety
/// For nonzero count, rows must identify count exclusively writable 64-bit words.
#[no_mangle]
pub unsafe extern "C" fn mail_download_order_imap_v1(rows: *mut u64, count: usize) {
    if count == 0 { return; }
    let rows = unsafe { slice::from_raw_parts_mut(rows, count) };
    rows.sort_unstable_by_key(|word| word ^ 0xffff_ffff_0000_0000);
}

/// One-based remote message numbers. Zero rows is a valid empty snapshot;
/// a negative count is not a snapshot and must never trigger reconciliation.
pub fn poll_start(count: i32, configured: i32, default_limit: i32) -> Option<i32> {
    if count < 0 {
        return None;
    }
    let limit = if configured < 0 { default_limit } else { configured };
    Some(if limit > 0 && count > limit { count - limit + 1 } else { 1 })
}

#[repr(i32)]
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Page {
    Keep,
    Exhausted,
    Probe,
}

/// Removing rows invalidates a cached answer. At the first sequence number
/// there is no earlier range to probe, even when the mailbox is empty.
pub fn after_headers(start: i32, unknown: bool, removed: bool) -> Page {
    if !unknown && !removed {
        Page::Keep
    } else if start == 1 {
        Page::Exhausted
    } else {
        Page::Probe
    }
}

/// Compatibility input can contain every signed i64 (including MIN) as well
/// as missing/unparseable UIDs. Bit 63 of the ordinal tags missing values;
/// the low 32 bits preserve server order for ties and for all missing rows.
pub fn order_compat(rows: &mut [[i64; 2]]) {
    rows.sort_unstable_by_key(|&[uid, index]| {
        (core::cmp::Reverse((index >= 0).then_some(uid)), index as u32)
    });
}

/// Search rows are themselves the keys, so equal values need no ordinal.
/// Ordered and ascending mailbox runs are linear and allocate no scratch.
pub fn order_search(rows: &mut [i64]) {
    if rows.windows(2).all(|pair| pair[0] >= pair[1]) { return; }
    if rows.windows(2).all(|pair| pair[0] <= pair[1]) {
        rows.reverse();
    } else {
        rows.sort_unstable_by(|a, b| b.cmp(a));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn search_order_preserves_every_numeric_row() {
        let mut rows = [i64::MIN, 4, 4, i64::MAX];
        order_search(&mut rows);
        assert_eq!(rows, [i64::MAX, 4, 4, i64::MIN]);
        rows.swap(0, 2);
        order_search(&mut rows);
        assert_eq!(rows, [i64::MAX, 4, 4, i64::MIN]);
    }

    #[test]
    fn poll_window_and_older_page_are_protocol_independent() {
        assert_eq!(poll_start(-1, 1, 1), None);
        assert_eq!(poll_start(0, 25, 10), Some(1));
        assert_eq!(poll_start(30, -1, 10), Some(21));
        assert_eq!(poll_start(30, 0, 10), Some(1));
        assert_eq!(poll_start(i32::MAX, 1, 10), Some(i32::MAX));
        assert_eq!(after_headers(1, false, false), Page::Keep);
        assert_eq!(after_headers(1, true, false), Page::Exhausted);
        assert_eq!(after_headers(1, false, true), Page::Exhausted);
        assert_eq!(after_headers(2, false, true), Page::Probe);
        assert_eq!(after_headers(2, true, false), Page::Probe);
        assert_eq!(after_headers(2, false, false), Page::Keep);
    }

    #[test]
    fn compatibility_order_keeps_nulls_last_and_equal_rows_stable() {
        let mut rows = [[0, i64::MIN], [5, 1], [i64::MIN, 2], [5, 3], [0, i64::MIN + 4], [i64::MAX, 5]];
        order_compat(&mut rows);
        assert_eq!(rows.map(|row| row[1] as u32), [5, 1, 3, 2, 0, 4]);
    }

    #[test]
    fn local_and_remote_precedence() {
        use Action::*;
        for pop3 in [false, true] {
            assert_eq!(classify(pop3, REMOTE_DELETED | LOCAL_PRESENT | LOCAL_DELETED), RefreshFlags);
            assert_eq!(classify(pop3, LOCAL_PRESENT | LOCAL_DELETED | LOCAL_DOWNLOADED), Skip);
            assert_eq!(classify(pop3, LOCAL_PRESENT | LOCAL_DOWNLOADED), RefreshFlags);
            assert_eq!(classify(pop3, LOCAL_PRESENT), Fetch);
            assert_eq!(classify(pop3, 0), Fetch);
        }
        assert_eq!(classify(false, REMOTE_FULL), Fetch);
        assert_eq!(classify(true, REMOTE_FULL | REMOTE_PARTIAL), SaveFull);
        assert_eq!(classify(true, REMOTE_PARTIAL), SavePartial);
        assert_eq!(classify(true, LOCAL_PRESENT | REMOTE_FULL), Fetch);
    }
}
