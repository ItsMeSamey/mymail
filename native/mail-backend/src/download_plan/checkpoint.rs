//! Per-folder progress. Neither an invalid provider snapshot nor a partial
//! response is evidence that the user's cached mailbox should be destroyed.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(i32)]
pub enum Epoch {
    Invalid,
    Keep,
    Bind,
    Reset,
    InvalidCount,
}

/// IMAP UIDVALIDITY is a non-zero unsigned 32-bit number. Validate before
/// returning any action that could clear a previously observed generation.
pub fn epoch(previous: Option<i64>, current: i64, count: i32) -> Epoch {
    if !(1..=i64::from(u32::MAX)).contains(&current) {
        Epoch::Invalid
    } else if count < 0 {
        Epoch::InvalidCount
    } else {
        match previous {
            None => Epoch::Bind,
            Some(value) if value == current => Epoch::Keep,
            Some(_) => Epoch::Reset,
        }
    }
}

/// Time-based POP watermarks cannot move backwards or absorb a message that
/// arrived while the current pass was in progress.
pub fn advance_pop(previous: i64, oldest: i64, started: i64) -> bool {
    previous < oldest && oldest < started
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bad_snapshots_never_authorize_cache_eviction() {
        for value in [i64::MIN, -1, 0, 1 << 32, i64::MAX] {
            assert_eq!(epoch(Some(7), value, 3), Epoch::Invalid);
        }
        assert_eq!(epoch(Some(1), 2, -1), Epoch::InvalidCount);
        assert_eq!(epoch(None, 1, 0), Epoch::Bind);
        assert_eq!(epoch(Some(1), 1, 5), Epoch::Keep);
        assert_eq!(epoch(Some(1), i64::from(u32::MAX), 0), Epoch::Reset);
    }

    #[test]
    fn oldest_must_be_strictly_inside_the_pass() {
        assert!(!advance_pop(11, 9, 20));
        assert!(!advance_pop(11, 11, 20));
        assert!(advance_pop(11, 12, 20));
        assert!(!advance_pop(11, 20, 20));
        assert!(!advance_pop(11, 21, 20));
    }
}
