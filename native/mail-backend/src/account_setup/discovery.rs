//! Finite discovery form policy. Nothing about an account or credential is
//! represented here: only the measured step, readiness and approval facts.
//! The host must verify the current OAuth attempt and commit authorization
//! through the current typed consent operation before navigation.
const STEP: usize = 3;
const EMAIL: usize = 0;
const OAUTH: usize = 1;
const PASSWORD: usize = 2;
const ERROR: usize = 4;
const LOADING: usize = 8;
const SETTINGS: usize = 16;
const UNTRUSTED: usize = 32;
const APPROVED: usize = 64;
const NEXT_VISIBLE: usize = 128;

const SHOW_EMAIL: i32 = 1 << 0;
const SHOW_ERROR: i32 = 1 << 1;
const SHOW_LOADING: i32 = 1 << 2;
const SHOW_PASSWORD: i32 = 1 << 3;
const SHOW_SUMMARY: i32 = 1 << 4;
const HAS_SETTINGS: i32 = 1 << 5;
const SHOW_UNTRUSTED: i32 = 1 << 6;
const SHOW_APPROVAL: i32 = 1 << 7;
const SHOW_OAUTH: i32 = 1 << 8;
const ENABLE_OAUTH: i32 = 1 << 9;
const SHOW_NEXT: i32 = 1 << 10;
const NEXT_SHIFT: u32 = 11;
const BACK_SHIFT: u32 = 13;
const UNTRUSTED_OAUTH: i32 = 1 << 15;
const OAUTH_STEP: i32 = 1 << 16;
const ACCEPT_OAUTH_SUCCESS: i32 = 1 << 17;

const fn rule(facts: usize) -> i32 {
    let step = facts & STEP;
    let error = facts & ERROR != 0;
    let loading = facts & LOADING != 0;
    let settings = facts & SETTINGS != 0;
    let untrusted = settings && facts & UNTRUSTED != 0;
    let approved = facts & APPROVED != 0;
    let ready = !loading && !error;
    let oauth_enabled = (settings && !untrusted) || approved;
    let mut rule = 0;
    if !loading { rule |= SHOW_EMAIL; }
    if error { rule |= SHOW_ERROR; }
    if loading { rule |= SHOW_LOADING; }
    if ready && step == PASSWORD { rule |= SHOW_PASSWORD; }
    if ready && step != EMAIL { rule |= SHOW_SUMMARY; }
    if settings { rule |= HAS_SETTINGS; }
    if untrusted { rule |= SHOW_UNTRUSTED; }
    if ready && untrusted { rule |= SHOW_APPROVAL; }
    if ready && step == OAUTH { rule |= SHOW_OAUTH; }
    if oauth_enabled { rule |= ENABLE_OAUTH; }
    if !error && facts & NEXT_VISIBLE != 0 { rule |= SHOW_NEXT; }
    let next = match step {
        EMAIL if !error => 1,
        PASSWORD => 2,
        3 => 3,
        _ => 0,
    };
    let back = if step != EMAIL { 3 } else if loading || error { 2 } else { 1 };
    if step == OAUTH {
        rule |= OAUTH_STEP;
        if untrusted { rule |= UNTRUSTED_OAUTH; }
    }
    // Validating the success payload is separate from the initial attempt
    // phase check; the host reads current facts again after comparing it.
    if settings && oauth_enabled { rule |= ACCEPT_OAUTH_SUCCESS; }
    rule | next << NEXT_SHIFT | back << BACK_SHIFT
}

const fn policy() -> [i32; 258] {
    let mut rules = [0; 258];
    let mut index = 0;
    while index < 256 {
        rules[index] = rule(index);
        index += 1;
    }
    // Imported discovery result: demo/password or explicit OAuth-first IMAP.
    // Only OAuth initializes the browser provider and hides the Next control.
    rules[256] = (PASSWORD as i32) | (1 << 2);
    rules[257] = (OAUTH as i32) | (1 << 3);
    rules
}

pub static POLICY: [i32; 258] = policy();

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn visibility_admission_and_effect_routes_are_distinct() {
        for facts in 0..256 {
            let plan = POLICY[facts];
            let step = facts & STEP;
            let loading = facts & LOADING != 0;
            let error = facts & ERROR != 0;
            let settings = facts & SETTINGS != 0;
            let needs_approval = facts & UNTRUSTED != 0;
            let approved = facts & APPROVED != 0;
            assert_eq!(plan & SHOW_ERROR != 0, error);
            assert_eq!(plan & SHOW_EMAIL != 0, !loading);
            assert_eq!(plan & SHOW_APPROVAL != 0, !loading && !error && settings && needs_approval);
            assert_eq!(plan & SHOW_OAUTH != 0, !loading && !error && step == OAUTH);
            assert_eq!(plan & ACCEPT_OAUTH_SUCCESS != 0,
                settings && (approved || !needs_approval));
            assert_eq!(plan & UNTRUSTED_OAUTH != 0, step == OAUTH && settings && needs_approval);
            assert_eq!((plan >> NEXT_SHIFT) & 3, match step {
                EMAIL if !error => 1, PASSWORD => 2, 3 => 3, _ => 0,
            });
            assert_eq!((plan >> BACK_SHIFT) & 3, match (step, loading || error) {
                (EMAIL, false) => 1, (EMAIL, true) => 2, _ => 3,
            });
        }
        assert_eq!(&POLICY[256..], &[6, 9]);
    }
}
