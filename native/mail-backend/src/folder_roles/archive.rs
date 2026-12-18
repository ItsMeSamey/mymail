//! Archive setup admission and progress. The host retains the exact dialog,
//! account, attempt and folder objects; text is never a transaction key.
const DISMISS: i32 = 1;
const TOGGLE: i32 = 2;
const NEXT: i32 = 4;
const PICK: i32 = 8;
const SAVE: i32 = 16;
const CREATE: i32 = 32;

const LOADING: i32 = 1;
const SAVING: i32 = 2;
const FAILED: i32 = 4;
const SELECTED_MEMBER: i32 = 8;

const CREATED: i32 = 5;
const FAILURE: i32 = 6;
const ELAPSED: i32 = 7;

pub(super) fn apply(frame: &mut [i32]) -> Option<()> {
    let [kind, facts, event]: [i32; 3] = (&*frame).try_into().ok()?;
    // Event zero projects the same action mask for rendering and admission.
    let result = match (kind, facts, event) {
        (0, 0, 0) => 0,
        (1, 0, 0) => DISMISS | TOGGLE | NEXT,
        (2, 0..=15, 0) => {
            // Creating a folder is available even while the lookup is pending.
            // Dismissing a chooser does not roll back an admitted save.
            let mut actions = DISMISS;
            if facts & SAVING == 0 {
                actions |= NEXT;
                if facts & (LOADING | FAILED) == 0 {
                    actions |= PICK;
                    if facts & SELECTED_MEMBER != 0 { actions |= SAVE; }
                }
            }
            actions
        }
        (3, 0, 0) => DISMISS | CREATE,
        (3, 1..=CREATED, 0) => 0,
        // 1 syncing, 2 local, 3 provider, 4 special-folder rules, 5 created.
        // A provider can omit intermediate messages. Only a live attempt may
        // advance or fail, and only the completed preview can close on timeout.
        (3, 1..=4, 2..=CREATED) if event > facts => event,
        (3, 1..=4, FAILURE) => 0,
        (3, CREATED, ELAPSED) => ELAPSED,
        (3, 0..=CREATED, 2..=ELAPSED) => -1,
        _ => return None,
    };
    frame[0] = result;
    Some(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn plan(kind: i32, facts: i32, signal: i32) -> i32 {
        let mut frame = [kind, facts, signal];
        apply(&mut frame).unwrap();
        frame[0]
    }

    #[test]
    fn chooser_and_editor_admit_only_live_actions() {
        assert_eq!(plan(0, 0, 0), 0);
        assert_eq!(plan(1, 0, 0), DISMISS | TOGGLE | NEXT);
        assert_eq!(plan(2, LOADING, 0), DISMISS | NEXT);
        assert_eq!(plan(2, FAILED, 0), DISMISS | NEXT);
        assert_eq!(plan(2, 0, 0), DISMISS | NEXT | PICK);
        assert_eq!(plan(2, SELECTED_MEMBER, 0), DISMISS | NEXT | PICK | SAVE);
        assert_eq!(plan(2, SELECTED_MEMBER | SAVING, 0), DISMISS);
        assert_eq!(plan(3, 0, 0), DISMISS | CREATE);
        for step in 1..=CREATED { assert_eq!(plan(3, step, 0), 0); }
    }

    #[test]
    fn progress_is_monotonic_and_close_is_terminal() {
        for step in 1..=4 {
            assert_eq!(plan(3, step, step + 1), step + 1);
            assert_eq!(plan(3, step, FAILURE), 0);
            assert_eq!(plan(3, step, ELAPSED), -1);
        }
        assert_eq!(plan(3, 3, 2), -1);
        assert_eq!(plan(3, 1, CREATED), CREATED);
        assert_eq!(plan(3, CREATED, FAILURE), -1);
        assert_eq!(plan(3, CREATED, ELAPSED), ELAPSED);
        assert_eq!(plan(3, 0, ELAPSED), -1);
    }
}
