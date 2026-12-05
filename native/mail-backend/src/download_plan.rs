//! Download planning on an ordered snapshot of server and local message flags.
use core::slice;

const LOCAL_PRESENT: u8 = 1;
const LOCAL_DELETED: u8 = 2;
const LOCAL_DOWNLOADED: u8 = 4;
const REMOTE_DELETED: u8 = 8;
const REMOTE_PARTIAL: u8 = 16;
const REMOTE_FULL: u8 = 32;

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

#[cfg(test)]
mod tests {
    use super::*;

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
