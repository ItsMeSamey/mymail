//! Cold editor policy. A shell policy only: Android's picker, opaque URI,
//! draft identity, profile writes and native Views stay with their owner.
use alloc::string::String;

const SAVING: u8 = 1;
const FAILED: u8 = 2;
const PICKING: u8 = 4;
const UNAVAILABLE: u8 = 8;
const SAVE_ERROR: u8 = 16;
const ERROR: u8 = UNAVAILABLE | SAVE_ERROR;
const APPLY: u8 = 32; // Start work / apply the image / publish a failed save.
const CLOSE: u8 = 64; // Publish the successful save after retiring its draft.

fn step(state: u8, event: u8, facts: u8) -> u8 {
    let (current, b, c) = (facts & 1 != 0, facts & 2 != 0, facts & 4 != 0);
    match event {
        // A different draft can still hold the Android launcher's pending request.
        0 if current && !b && state & SAVING == 0 => {
            (if state & ERROR == UNAVAILABLE { state & !ERROR } else { state }) | PICKING | APPLY
        }
        1 if !current => state & !PICKING,
        // Unavailable wins over a result, and leaves any previous URI untouched.
        1 if b => (state & !(PICKING | ERROR)) | UNAVAILABLE,
        1 if c => (state & !(PICKING | ERROR)) | APPLY,
        1 => state & !PICKING,
        2 if current && state & SAVING == 0 => (state & !(FAILED | ERROR)) | SAVING | APPLY,
        // Late callbacks clear the retired draft's busy bit without painting the new draft.
        3 if !current => state & !SAVING,
        3 if b => (state & !SAVING) | CLOSE,
        3 => {
            let settled = (state & !SAVING) | FAILED | APPLY;
            if c { (settled & !ERROR) | SAVE_ERROR } else { settled }
        }
        _ => state,
    }
}

fn mode(target: u8, current_avatar: u8) -> u8 {
    // COLOR, CURRENT, MONOGRAM, ICON, IMAGE; live types are monogram/icon/image.
    if target == 1 { current_avatar + 2 } else { target }
}

/// 1,024 one-code-unit receipts followed by the 5x3 editor mode choices.
/// This is generated once; no runtime crossing per edit, text change or frame.
pub fn append_table(out: &mut String) {
    for event in 0..4 {
        for facts in 0..8 {
            for state in 0..32 {
                out.push(char::from(step(state, event, facts)));
            }
        }
    }
    for target in 0..5 {
        for kind in 0..3 {
            out.push(char::from(mode(target, kind)));
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn picker_is_exclusive_and_stale_completion_only_unblocks_old_draft() {
        assert_eq!(step(0, 0, 3), 0);
        assert_eq!(step(0, 0, 0), 0);
        assert_eq!(step(SAVING, 0, 1), SAVING);
        assert_eq!(step(UNAVAILABLE, 0, 1), PICKING | APPLY);
        assert_eq!(step(SAVE_ERROR, 0, 1), SAVE_ERROR | PICKING | APPLY);
        assert_eq!(step(PICKING | SAVE_ERROR, 1, 4), SAVE_ERROR);
        assert_eq!(step(PICKING, 1, 7), UNAVAILABLE);
        assert_eq!(step(PICKING, 1, 1), 0);
        assert_eq!(step(PICKING | UNAVAILABLE, 1, 5), APPLY);
    }

    #[test]
    fn retained_screen_can_retry_failed_save_or_retire_only_its_current_success() {
        assert_eq!(step(FAILED | SAVE_ERROR, 2, 1), SAVING | APPLY);
        assert_eq!(step(SAVING, 2, 1), SAVING);
        assert_eq!(step(SAVING, 3, 4), 0);
        assert_eq!(step(SAVING, 3, 5), FAILED | SAVE_ERROR | APPLY);
        assert_eq!(step(SAVING | UNAVAILABLE, 3, 5), FAILED | SAVE_ERROR | APPLY);
        assert_eq!(step(SAVING, 3, 1), FAILED | APPLY);
        assert_eq!(step(SAVING, 3, 3), CLOSE);
        let mut wire = String::new();
        append_table(&mut wire);
        assert_eq!(wire.len(), 1039);
        assert_eq!(&wire.as_bytes()[1024..], &[0,0,0,2,3,4,2,2,2,3,3,3,4,4,4]);
    }
}
