//! Onboarding navigation and permission transitions. No saved credentials,
//! account IDs, Android objects or persistent native handles enter this reducer.

// Route slots in the host's registry. Only completion replaces the welcome stack.
const WELCOME: i32 = 0;
const SETUP: i32 = 1;
const IMPORT: i32 = 2;
const PERMISSIONS: i32 = 3;
const INCLUSIVE: i32 = 1 << 4;

// UI status slots: Unknown, Granted, Denied. A negative probe isn't a user
// denial; only an explicit activity result sets Denied.
const UNKNOWN: i32 = 0;
const GRANTED: i32 = 1;
const DENIED: i32 = 2;

fn rows(contacts: i32, notifications: i32, visible: bool) -> i32 {
    contacts | (notifications << 2) | ((visible as i32) << 4)
}

/// V1 input order matches Onboarding. Results are route slots, setup flags,
/// effect slots, row snapshots, or the footer target, depending on the event.
pub fn transition(input: i32, a: i32, b: i32, flag: bool) -> i32 {
    match input {
        0 => WELCOME,
        1 => SETUP,
        2 => IMPORT,
        3 => PERMISSIONS | (WELCOME << 2) | INCLUSIVE,
        4 => {
            // A saved stack can outlive credentials. Resume only with a retained
            // setup owner; after process loss even a validation shortcut resets.
            let restore = a != 0 && b != 0;
            let validate = flag && (a == 0 || restore);
            (restore as i32) | ((validate as i32) << 1)
        }
        5 => 0, // request contacts
        6 => 1, // request notifications
        7 => 2, // Next, Skip and system Back all finish
        8 => {
            // Platform probe order: GrantedImplicitly, Granted, Denied.
            if !(1..=2).contains(&a) || !(0..=2).contains(&b) {
                return -1;
            }
            let initial = |probe| if probe == 1 { GRANTED } else { UNKNOWN };
            rows(initial(a), initial(b), b != 0)
        }
        9 | 10 => {
            let answer = if flag { GRANTED } else { DENIED };
            if input == 9 { rows(answer, b, false) } else { rows(a, answer, false) }
        }
        11 => (a == GRANTED && (!flag || b == GRANTED)) as i32,
        _ => -1,
    }
}
