//! One Android Inbox subscription or ViewModel, without platform references.
//! Retained rows may remain visible, but only a freshly committed generation
//! may authorize reader preparation or local-sync consumption.
pub const WORDS: usize = 4;
const SOURCE: usize = 0;
const LAST_REVISION: usize = 1;
const REVISION: usize = 2;
const PHASE: usize = 3;

const DETACHED: i64 = 0;
const AWAITING: i64 = 1;
const PUBLISHING: i64 = 2;
const SHOWN: i64 = 3;
const FAILED: i64 = 4;

fn issue(state: &mut [i64; WORDS]) -> bool {
    let Some(generation) = state[SOURCE].checked_add(1) else { return false; };
    state[SOURCE] = generation;
    state[REVISION] = 0;
    state[PHASE] = AWAITING;
    true
}

/// The host owns its exact LiveData, coroutine and listener identities. Invoke
/// prepare before notifying error observers; commit only after that potentially
/// reentrant effect returns. A failed result never replaces the retained rows.
pub fn step(state: &mut [i64; WORDS], event: i32, owner: i64, facts: i32) -> bool {
    if !(DETACHED..=FAILED).contains(&state[PHASE]) || state[SOURCE] < 0 {
        return false;
    }
    if event == 0 {
        if owner != 0 || !(0..=3).contains(&facts) { return false; }
        let force = facts & 1 != 0;
        let equal = facts & 2 != 0;
        if !force && equal && state[PHASE] != DETACHED { return false; }
        return issue(state);
    }
    if owner == 0 || owner != state[SOURCE] || state[PHASE] == DETACHED || facts != 0 {
        return false;
    }
    match event {
        1 => {
            state[REVISION] = 0;
            state[PHASE] = PUBLISHING;
        }
        2 if state[PHASE] == PUBLISHING => {
            state[LAST_REVISION] = state[LAST_REVISION].wrapping_add(1);
            state[REVISION] = state[LAST_REVISION];
            state[PHASE] = SHOWN;
        }
        3 => {
            state[REVISION] = 0;
            state[PHASE] = FAILED;
        }
        4 => return state[PHASE] == FAILED,
        5 => {
            state[REVISION] = 0;
            state[PHASE] = DETACHED;
        }
        // Retry must still own the exact originally failed generation after
        // the intervening platform log, which can run another request.
        6 if state[PHASE] == FAILED => return issue(state),
        _ => return false,
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn identical_swipe_keeps_the_observer_and_last_good_revision() {
        let mut s = [0; WORDS];
        assert!(step(&mut s, 0, 0, 0));
        assert!(step(&mut s, 1, 1, 0));
        assert!(step(&mut s, 2, 1, 0));
        assert!(!step(&mut s, 0, 0, 2));
        assert_eq!(s, [1, 1, 1, SHOWN]);
        assert!(step(&mut s, 0, 0, 3));
        assert_eq!(s, [2, 1, 0, AWAITING]);
    }

    #[test]
    fn failure_retains_rows_but_revokes_proof_and_retries_only_its_source() {
        let mut s = [3, 15, 15, SHOWN];
        assert!(!step(&mut s, 4, 3, 0));
        assert!(!step(&mut s, 3, 2, 0));
        assert!(step(&mut s, 3, 3, 0));
        assert!(step(&mut s, 4, 3, 0));
        assert_eq!(s, [3, 15, 0, FAILED]);
        assert!(step(&mut s, 6, 3, 0));
        assert!(!step(&mut s, 4, 3, 0));
        assert!(!step(&mut s, 4, 4, 0));
        assert!(step(&mut s, 1, 4, 0));
        assert!(step(&mut s, 2, 4, 0));
        assert_eq!(s, [4, 16, 16, SHOWN]);
    }

    #[test]
    fn reentry_and_detach_cannot_publish_or_cancel_the_replacement() {
        let mut s = [14, 39, 39, SHOWN];
        assert!(step(&mut s, 1, 14, 0));
        assert_eq!(s[REVISION], 0);
        assert!(step(&mut s, 0, 0, 1)); // synchronous replacement by the error observer
        assert!(!step(&mut s, 2, 14, 0));
        assert!(!step(&mut s, 5, 14, 0));
        assert!(step(&mut s, 5, 15, 0));
        assert!(!step(&mut s, 1, 15, 0));
        assert!(step(&mut s, 0, 0, 1));
        assert!(!step(&mut s, 3, 15, 0));
        assert!(step(&mut s, 1, 16, 0));
        assert!(step(&mut s, 2, 16, 0));
        assert_eq!(s, [16, 40, 40, SHOWN]);
    }

    #[test]
    fn retry_after_log_never_reissues_a_replaced_or_recovered_generation() {
        let mut s = [2, 9, 0, FAILED];
        assert!(step(&mut s, 4, 2, 0));
        assert!(step(&mut s, 0, 0, 1));
        assert!(step(&mut s, 3, 3, 0));
        assert!(!step(&mut s, 6, 2, 0)); // a newer failure is not the old retry's authorization
        assert!(step(&mut s, 4, 3, 0));
        assert!(step(&mut s, 1, 3, 0));
        assert!(step(&mut s, 2, 3, 0));
        assert!(!step(&mut s, 6, 3, 0)); // same source recovered synchronously
        assert_eq!(s, [3, 10, 10, SHOWN]);
    }

    #[test]
    fn invalid_protocol_does_not_change_existing_authority() {
        let mut s = [i64::MAX, 22, 22, SHOWN];
        let before = s;
        assert!(!step(&mut s, 0, 0, 1));
        assert!(!step(&mut s, 0, 0, 4));
        assert!(!step(&mut s, 1, i64::MAX, 2));
        assert!(!step(&mut s, 2, i64::MAX, 0));
        assert!(!step(&mut s, 6, i64::MAX, 0));
        assert_eq!(s, before);
    }
}
