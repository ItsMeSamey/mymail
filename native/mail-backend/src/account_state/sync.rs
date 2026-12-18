//! Refresh decisions are derived from observations, not account identifiers.
//! The host serializes pull completion, snapshots live permissions and owns
//! provider calls. Inbound-only refresh has no path to pending writes.

pub const fn folder(local: bool, missing: bool, enabled: bool, active: bool) -> bool {
    !local && !missing && (enabled || active)
}

#[repr(u8)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Admission { Authenticate, Inbound, Replay }
pub const fn admit(auth_problem: bool, inbound: bool) -> Admission {
    if auth_problem { Admission::Authenticate }
    else if inbound { Admission::Inbound }
    else { Admission::Replay }
}

#[repr(u8)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Outcome { Success, ProviderFailure, QueueFailure, Review }
pub const fn finish(failed: bool, queue_error: bool, held: bool) -> Outcome {
    if failed { Outcome::ProviderFailure }
    else if held { Outcome::Review }
    else if queue_error { Outcome::QueueFailure }
    else { Outcome::Success }
}

/// Bits: publish to listener, post notification, post silently.
pub const fn incoming(eligible: bool, seen: bool, notified: bool) -> u8 {
    let post = if !eligible { 0 } else if notified { 6 } else { 2 };
    post | ((!seen) as u8)
}

#[repr(u8)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum FlagChange { Keep, ClearNotification, Remove }
pub const fn changed(removed: bool, eligible: bool) -> FlagChange {
    if removed { FlagChange::Remove }
    else if eligible { FlagChange::Keep }
    else { FlagChange::ClearNotification }
}

// One cursor per queued pull. Low nibble is the next operation (wire order:
// LaunchBackend.Pull); bit 4 remembers a metadata or folder failure. Such a
// failure does not stop later folders, but it suppresses the final scope read.
const fn advance_pull(state: u8, ok: bool) -> u8 {
    const CHECK: u8 = 0;
    const METADATA: u8 = 1;
    const RECHECK: u8 = 2;
    const OPEN: u8 = 3;
    const NEXT: u8 = 4;
    const VERIFY_FOLDER: u8 = 5;
    const ELIGIBLE: u8 = 6;
    const SYNC: u8 = 7;
    const CONFIRM: u8 = 8;
    const SUCCESS: u8 = 9;
    const FAILURE: u8 = 10;
    const FAILED: u8 = 16;

    let prior = state & FAILED;
    let recorded = if ok { prior } else { FAILED };
    match state & 15 {
        CHECK if ok => METADATA,
        METADATA => RECHECK | recorded,
        RECHECK if ok => OPEN | prior,
        OPEN if ok => NEXT | prior,
        // NEXT consumes an iterator entry before VERIFY_FOLDER. There is
        // no path back to SYNC without advancing the iterator and scope.
        NEXT if ok => VERIFY_FOLDER | prior,
        NEXT if prior == 0 => CONFIRM,
        VERIFY_FOLDER if ok => ELIGIBLE | prior,
        ELIGIBLE if ok => SYNC | prior,
        ELIGIBLE => NEXT | prior,
        SYNC => NEXT | recorded,
        CONFIRM if ok && prior == 0 => SUCCESS,
        _ => FAILURE,
    }
}

// Keep observations ordered: account, Android background settings, activation,
// interval, missing-credential predicate, and OAuth session. An admitted
// step advances exactly once; each denial owns a stable diagnostic index.
const fn periodic_step(stage: u8, accepted: bool) -> u8 {
    if accepted { stage + 1 } else { !stage }
}

// There is no retry after an incomplete or ambiguous interruption alone.
const fn periodic_finish(failed: bool, incomplete: bool) -> u8 {
    if failed { 1 } else if incomplete { 0 } else { 2 }
}

pub const PERIODIC_LOGS: &str = concat!(
    "Retiring periodic mail sync for a missing account.\0",
    "Background sync is disabled. Skipping mail sync.\0",
    "Account is not active. Skipping periodic mail sync.\0",
    "Periodic mail sync has been disabled for this account. Skipping mail sync.\0",
    "Password for this account is missing. Skipping mail sync.\0",
    "Account requires sign-in. Skipping mail sync.",
);

/// Compile the finite policy for callback hot paths. No JNI per event.
pub const PLAN: [u8; 136] = {
    let mut table = [0; 136];
    let mut i = 0;
    while i < table.len() {
        let (a, b, c, d) = (i & 1 != 0, i & 2 != 0, i & 4 != 0, i & 8 != 0);
        table[i] = match i {
            0..=15 => folder(a, b, c, d) as u8,
            16..=23 => admit(a, b) as u8,
            24..=31 => finish(a, b, c) as u8,
            32..=39 => incoming(a, b, c),
            40..=47 => changed(a, b) as u8,
            48..=55 => (a && (!b || c)) as u8, // requested, role specified, role still matches
            56..=119 => advance_pull(((i - 56) / 2) as u8, a),
            120..=131 => periodic_step(((i - 120) / 2) as u8, a),
            _ => periodic_finish(a, b),
        };
        i += 1;
    }
    table
};

/// [remaining, any failure, completed slot 0, ...]. Return 0 for wait or
/// duplicate, 1/2 exactly once for success/failure. No callback is invoked
/// while the caller owns the progress lock.
pub fn complete(progress: &mut [i32], slot: usize, success: bool) -> i32 {
    if progress.len() < 3 || slot >= progress.len() - 2 { return -1; }
    if progress[0] == 0 || progress[slot + 2] != 0 { return 0; }
    if progress[0] < 0 || progress[0] as usize > progress.len() - 2 { return -1; }
    progress[slot + 2] = 1;
    if !success { progress[1] = 1; }
    progress[0] -= 1;
    if progress[0] > 0 { 0 } else if progress[1] == 0 { 1 } else { 2 }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn inbound_never_writes_and_local_folders_are_not_refresh_targets() {
        assert_eq!(admit(false, true), Admission::Inbound);
        assert_eq!(admit(true, false), Admission::Authenticate);
        assert_eq!(admit(true, true), Admission::Authenticate);
        assert!(!folder(true, false, true, true));
        assert!(!folder(false, true, true, true));
        assert!(folder(false, false, false, true));
        assert_eq!(finish(true, true, true), Outcome::ProviderFailure);
        assert_eq!(finish(false, true, true), Outcome::Review);
    }

    #[test]
    fn periodic_admission_preserves_first_denial_and_retry_precedence() {
        for (index, diagnostic) in PERIODIC_LOGS.split('\0').enumerate() {
            assert!(!diagnostic.is_empty());
            let state = index as u8;
            assert_eq!(PLAN[120 + 2 * index], !state);
            assert_eq!(PLAN[121 + 2 * index], state + 1);
        }
        assert_eq!(PERIODIC_LOGS.split('\0').count(), 6);
        assert_eq!(&PLAN[120..132], &[255, 1, 254, 2, 253, 3, 252, 4, 251, 5, 250, 6]);
        assert_eq!(&PLAN[132..], &[2, 1, 0, 1]);
    }

    #[test]
    fn notification_and_completion_are_once_only() {
        assert_eq!(incoming(true, false, false), 3);
        assert_eq!(incoming(true, false, true), 7);
        assert_eq!(incoming(false, true, false), 0);
        assert_eq!(changed(true, true), FlagChange::Remove);
        let mut progress = [2, 0, 0, 0];
        assert_eq!(complete(&mut progress, 1, false), 0);
        assert_eq!(complete(&mut progress, 1, true), 0);
        assert_eq!(complete(&mut progress, 0, true), 2);
        assert_eq!(complete(&mut progress, 0, true), 0);
    }
}
