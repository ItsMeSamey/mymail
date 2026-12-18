//! Authority-free presentation policy. Only transition facts cross this boundary;
//! the platform keeps every actual view, job, account, permission and renderer.
const HTML: i32 = 1;
const KNOWN: i32 = 2;
const HIDDEN: i32 = 4;
const GRANTED: i32 = 8;
const NOTIFY: i32 = 16;
const REMOUNT: i32 = 32;
const SHOW: i32 = 48;

/// Low four bits describe this body. Effects never survive the call. In
/// particular, an image discovered by a renderer is not consent to fetch it.
pub fn document(state: i32, event: i32, closed: bool, readable: bool) -> i32 {
    if state & !15 != 0 { return 0; }
    if closed { return state; }
    match event {
        0 => state | HTML,
        1 => state & !HTML,
        // Expose presence before consulting the user's current choice.
        2 => state | KNOWN,
        3 if state & (HTML | KNOWN) == (HTML | KNOWN) => state | GRANTED,
        4 => state | KNOWN | HIDDEN,
        5 if !readable && state & (HTML | GRANTED) == (HTML | GRANTED) =>
            (state & !GRANTED) | REMOUNT,
        6 if !readable => state | GRANTED | SHOW,
        // Sample again after the host effect. A reentrant renderer callback
        // can already have published the same visibility.
        7..=9 => {
            let next = match event {
                7 => state | KNOWN | HIDDEN,
                8 => state & !HIDDEN,
                _ => state & !(KNOWN | HIDDEN),
            };
            if next == state { state } else { next | NOTIFY }
        }
        _ => state,
    }
}

const WAIT: i32 = 1;
const ACTIVE: i32 = 2;
const CHECK: i32 = 3;
const DELIVER: i32 = 4;

/// The request and exact coroutine Job are compared by identity on Android.
/// Failed or empty lookups are consumed. Loss of selection alone permits a
/// fresh lookup later, not publication of the previous result.
pub fn contact(state: i32, event: i32, current: bool, value: bool) -> i32 {
    match (event, state) {
        (0, _) => WAIT,                         // replace
        (1, _) => 0,                            // clear
        (2, WAIT | ACTIVE) => WAIT,             // pause
        (3, WAIT | ACTIVE) if current => ACTIVE, // start, including a cancelled job
        (4, ACTIVE) if !current => WAIT,
        (4, ACTIVE) if value => CHECK,
        (5, CHECK) if current && value => DELIVER,
        _ => 0,
    }
}

const PENDING: i32 = 1;
const SHOW_CHOICE: i32 = 2;
const HIDE_CHOICE: i32 = 4;
const REFRESH: i32 = 16;
const REMOVE: i32 = 32;
const BIND: i32 = 48;
const BIND_CONTACTS: i32 = 64;
const TURN_ON: i32 = 80;
const TURN_OFF: i32 = 96;

/// The selected page owns the explicit user override. A forecast reserves
/// a disabled button only; it cannot grant image permission to a document.
pub fn header(state: i32, event: i32, a: bool, b: bool, c: bool) -> i32 {
    let choice = state & (SHOW_CHOICE | HIDE_CHOICE);
    if state & !7 != 0 || choice == (SHOW_CHOICE | HIDE_CHOICE) { return HIDE_CHOICE | REMOVE; }
    match event {
        0 if a && !b && !c && choice != SHOW_CHOICE => state | PENDING | REFRESH,
        0 | 1 if state & PENDING != 0 => choice | REMOVE,
        2 if !a || state & PENDING == 0 => choice | REMOVE,
        3 if a => choice | if c { BIND_CONTACTS } else { BIND },
        3 if b => choice | REMOVE, // only the body which owns the old consent
        4 if state & PENDING == 0 && a == b =>
            if a { HIDE_CHOICE | TURN_OFF } else { SHOW_CHOICE | TURN_ON },
        5 if choice == SHOW_CHOICE || choice == 0 && a => state | TURN_ON,
        _ => state,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn callbacks_are_edge_triggered_and_never_grant_themselves() {
        let apply = |s, event| document(s & 15, event, false, false);
        let found = apply(apply(0, 0), 2);
        assert_eq!(found, HTML | KNOWN);
        let blocked = apply(found, 4);
        assert_eq!(blocked, HTML | KNOWN | HIDDEN);
        assert_eq!(apply(blocked, 7), blocked);
        assert_eq!(document(blocked, 6, true, false), blocked);
        assert_eq!(document(blocked, 6, false, true), blocked);
        let grant = apply(blocked, 6);
        assert_eq!(grant, blocked | GRANTED | SHOW);
        let shown = apply(grant, 8);
        assert_eq!(shown, HTML | KNOWN | GRANTED | NOTIFY);
        assert_eq!(apply(shown, 8), shown & 15);
        let hide = apply(shown, 5);
        assert_eq!(hide, HTML | KNOWN | REMOUNT);
        let reentrant = apply(hide, 7);
        assert_eq!(reentrant, blocked | NOTIFY);
        assert_eq!(apply(reentrant, 7), blocked);
        assert_eq!(apply(blocked, 9), HTML | NOTIFY);
    }

    #[test]
    fn plain_and_early_user_grants_remain_distinct() {
        assert_eq!(document(0, 3, false, false), 0);
        assert_eq!(document(HTML | KNOWN, 3, false, false), HTML | KNOWN | GRANTED);
        let granted = document(0, 6, false, false) & 15;
        assert_eq!(granted, GRANTED);
        let plain = document(granted, 1, false, false);
        assert_eq!(document(plain, 5, false, false), granted);
    }

    #[test]
    fn forecast_is_not_a_manual_choice() {
        for choice in [0, SHOW_CHOICE, HIDE_CHOICE] {
            for external in [false, true] {
                for always in [false, true] {
                    for plain in [false, true] {
                        let forecast = header(choice, 0, external, always, plain);
                        assert_eq!(forecast & PENDING != 0, external && !always && !plain && choice != SHOW_CHOICE);
                        assert_eq!(header(forecast & 7, 1, false, false, false) & 7, choice);
                        let grant = header(choice, 5, always, false, false);
                        assert_eq!(grant & !7 == TURN_ON, choice == SHOW_CHOICE || choice == 0 && always);
                    }
                }
            }
        }
        assert_eq!(header(PENDING, 4, false, false, false), PENDING);
        assert_eq!(header(0, 4, true, false, false), 0);
        assert_eq!(header(0, 4, false, false, false), SHOW_CHOICE | TURN_ON);
        assert_eq!(header(0, 4, true, true, false), HIDE_CHOICE | TURN_OFF);
        assert_eq!(header(PENDING, 3, true, false, true), BIND_CONTACTS);
        assert_eq!(header(PENDING, 3, false, false, false), PENDING);
        assert_eq!(header(PENDING, 3, false, true, false), REMOVE);
    }

    #[test]
    fn contact_needs_lookup_and_authorization_in_one_lifetime() {
        assert_eq!(contact(0, 0, true, false), WAIT);
        assert_eq!(contact(WAIT, 3, true, false), ACTIVE);
        assert_eq!(contact(ACTIVE, 4, false, true), WAIT);
        assert_eq!(contact(ACTIVE, 4, true, false), 0);
        assert_eq!(contact(ACTIVE, 4, true, true), CHECK);
        assert_eq!(contact(CHECK, 5, true, false), 0);
        assert_eq!(contact(CHECK, 5, true, true), DELIVER);
        for state in [WAIT, ACTIVE, CHECK] {
            let cleared = contact(state, 1, true, true);
            let paused = contact(state, 2, true, true);
            assert_eq!(contact(cleared, 5, true, true), 0);
            assert_eq!(contact(paused, 5, true, true), 0);
        }
    }
}
