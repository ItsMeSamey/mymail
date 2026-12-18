//! General Settings search navigation. The host owns the FragmentManager,
//! current menu, query, localized destination identity and back animation.
const REPLAY: i32 = 1;
const HOME: i32 = 2;
const CLOSING: i32 = 4;

// Low three bits are durable until the next host event. The high bits are a
// single effect; the new state must be published before callbacks can reenter.
#[repr(i32)]
#[derive(Clone, Copy)]
enum Action {
    None, Reject, Accept, Replay, PushSearch, PopSearch, Close,
    CollapseEditor, Finish, ConnectedApps, ReplaceResult, PushResult,
}
use Action::*;

const fn result(state: i32, action: Action) -> i32 {
    state | ((action as i32) << 3)
}

pub fn transition(state: i32, event: i32, facts: i32) -> i32 {
    let state = state & 7;
    let a = facts & 1 != 0;
    let b = facts & 2 != 0;
    let c = facts & 4 != 0;
    match event {
        // Boot: home flag, persisted expansion, has saved activity bundle.
        0 => {
            let replay = if c { b } else { a };
            result((if a { HOME } else { 0 }) | (if replay { REPLAY } else { 0 }), None)
        }
        // Binding considers either a one-shot replay or the already mounted Search fragment.
        1 if state & REPLAY != 0 || a => result(state & !REPLAY, Replay),
        // Expand: state saved, Search already present.
        2 => result(state, if a { Reject } else if b { Accept } else { PushSearch }),
        // Collapse can reenter from an automatic editor retirement or a fragment pop.
        3 if state & CLOSING != 0 => result(state, Accept),
        3 if a => result(state, Reject),
        3 if b => result(state | CLOSING, PopSearch),
        3 => result(state, Close),
        // Committed fragment-owned pop: retire editor without another pop/finish.
        4 if state & CLOSING == 0 && a => result(state | CLOSING, CollapseEditor),
        5 => result(state & !CLOSING, None),
        // Connected apps uses its own activity; keep the Search root and editor.
        6 if a => result(state, ConnectedApps),
        6 if state & HOME != 0 => result(state & !HOME, ReplaceResult),
        6 => result(state, PushResult),
        // A refused collapse must restore exactly the previous home flag.
        7 => result((state & !HOME) | if a { HOME } else { 0 }, None),
        // Re-read after Android's potentially reentrant pop.
        8 if state & HOME != 0 => result(state, Finish),
        _ => result(state, None),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn home_result_refused_by_saved_state_restores_home() {
        let start = transition(0, 0, 1);
        assert_eq!(start, HOME | REPLAY);
        let replay = transition(start, 1, 0);
        assert_eq!(replay, result(HOME, Replay));
        assert_eq!(transition(HOME, 6, 1), result(HOME, ConnectedApps));
        let result_open = transition(HOME, 6, 0);
        assert_eq!(result_open, result(0, ReplaceResult));
        assert_eq!(transition(result_open & 7, 3, 1), result(0, Reject));
        let rolled_back = transition(0, 7, 1);
        assert_eq!(rolled_back, HOME);
        assert_eq!(transition(rolled_back, 8, 0), result(HOME, Finish));
    }

    #[test]
    fn fragment_and_editor_pop_do_not_request_a_second_pop() {
        let committing = transition(0, 4, 1);
        assert_eq!(committing, result(CLOSING, CollapseEditor));
        assert_eq!(transition(committing & 7, 3, 3), result(CLOSING, Accept));
        let popping = transition(0, 3, 2);
        assert_eq!(popping, result(CLOSING, PopSearch));
        assert_eq!(transition(popping & 7, 4, 1), CLOSING);
        assert_eq!(transition(CLOSING, 5, 0), 0);
        assert_eq!(transition(HOME, 0, 5), HOME); // saved root may restore unexpanded
        assert_eq!(transition(0, 2, 0), result(0, PushSearch));
    }
}
