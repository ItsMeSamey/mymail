//! Selected page's speculative lease. The synchronous Android host owns the
//! read, optional Inbox projection, and local fallback objects. Do not cancel a
//! read after its ownership was transferred to the resident loader.

const RESERVING: u64 = 16;
const READ: u64 = 32;
const INBOX: u64 = 64;
const ACTIVE: u64 = 128;
const ADMIT: u64 = 1;
const USE_INBOX: u64 = 2;

pub fn step(owner: u64, event: i32, ticket: u64, fact: bool) -> u64 {
    let owner = owner & !15;
    let epoch = owner & !255;
    let newer = epoch.wrapping_add(256);
    match event {
        0 => newer | RESERVING,
        _ if epoch >> 8 != ticket => owner,
        5 => newer,
        1 if owner & RESERVING != 0 => epoch | ACTIVE | READ | ADMIT | if fact { INBOX } else { 0 },
        2 if owner & READ != 0 => (owner & !READ) | ADMIT,
        // One Inbox attempt. The ordinary local theme remains a fallback and
        // owns its own exact window/info consumption, including after reattach.
        3 if owner & INBOX != 0 => (owner & !INBOX) | ADMIT | USE_INBOX,
        3 if owner & ACTIVE != 0 => owner | ADMIT,
        4 if owner & ACTIVE != 0 && (!fact || owner & INBOX != 0) => owner | ADMIT,
        _ => owner,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn as_owner(plan: u64) -> u64 { plan & !15 }

    #[test]
    fn failed_or_claimed_inbox_attempt_leaves_local_theme_and_independent_read() {
        let starting = step(0, 0, 0, false);
        let ticket = starting >> 8;
        let active = step(starting, 1, ticket, true);
        assert_eq!(active & 15, ADMIT);
        assert_ne!(step(active, 4, ticket, true) & ADMIT, 0);
        let themed = step(active, 3, ticket, false);
        assert_eq!(themed & 15, ADMIT | USE_INBOX);
        assert_eq!(step(themed, 3, ticket, false) & 15, ADMIT);
        assert_eq!(step(themed, 4, ticket, true) & 15, 0);
        let read = step(themed, 2, ticket, false);
        assert_eq!(read & 15, ADMIT);
        assert_eq!(step(read, 2, ticket, false) & 15, 0);
        assert_eq!(step(read, 4, ticket, false) & 15, ADMIT);
    }

    #[test]
    fn superseded_same_reference_start_cannot_arm_or_take_another_lease() {
        let first = step(0, 0, 0, false);
        let second = step(first, 0, 0, false);
        assert_ne!(first >> 8, second >> 8);
        for stale in 1..=5 {
            assert_eq!(step(second, stale, first >> 8, true), second);
        }
        let live = step(second, 1, second >> 8, false);
        let retired = step(as_owner(live), 5, second >> 8, false);
        for late in 1..=5 {
            assert_eq!(step(retired, late, second >> 8, false), retired);
        }
    }
}
