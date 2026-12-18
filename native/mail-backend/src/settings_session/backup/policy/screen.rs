//! Backup presentation. No account, document or credential crosses the
//! boundary. Send finite patches once, not a callback per rendered row.
//! -1 preserves a host field, even for restored or unusual combinations.
use alloc::vec::Vec;

const K: i32 = -1;
const DISABLED: i32 = 0;
const ENABLED: i32 = 1;
const INVISIBLE: i32 = 2;
const GONE: i32 = 3;

type Import = [i32; 10];
// list visible/enabled, import, close, later, picker visible/enabled,
// loading, importing, status. Button and status ordinals are pinned host-side.
const FAILURE: Import = [0,K,DISABLED,K,K,1,1,0,0,8];
const IMPORT: [Import; 8] = [
    [K,K,K,K,K,K,0,K,K,0], // launch picker
    [K,K,K,K,K,K,1,K,K,K], // cancelled
    [K,0,K,K,K,0,K,1,K,0], // reading
    [K,0,INVISIBLE,K,K,K,K,K,1,1], // committing
    [K,K,DISABLED,K,K,1,1,0,K,6], // read failed
    FAILURE,
    [0,K,DISABLED,K,K,1,1,0,0,10], // interrupted; never auto-repeat
    [K,K,K,K,K,K,K,K,K,9], // credential write failed
];

fn selection(mask: i32) -> Import {
    let mut patch = if mask & 4 == 0 { [1,K,K,K,K,0,K,0,K,K] }
        else { [K,K,K,K,K,K,K,K,K,0] };
    if mask & 2 == 0 { // Never unhide import while committing.
        if mask & 1 != 0 { patch[1] = 1; patch[2] = ENABLED; }
        else { patch[2] = DISABLED; }
        patch[8] = 0;
    }
    patch
}

fn completion(mask: i32) -> Import {
    if mask & 1 == 0 { return FAILURE; }
    let status = match (mask >> 1) & 3 {
        1 => 3, 2 => 4, 3 => 5,
        _ if mask & 8 != 0 => 7,
        _ => 2,
    };
    [K,1,GONE,ENABLED,i32::from(mask & 6 != 0),K,K,K,0,status]
}

// Status -> aggregate bit mask, requires action, click (none/toggle/password/OAuth).
const ROWS: [[i32; 3]; 6] = [
    [0,0,1], [0,0,0], [1,0,0], [3,1,2], [5,1,3], [8,0,0],
];

fn account(mask: i32) -> i32 {
    if mask & 1 != 0 { 5 } // errors win even if also in the imported list
    else if mask & 2 == 0 { 1 }
    else if mask & 4 != 0 { 4 } // authorize before prompting
    else if mask & 24 != 0 { 3 }
    else { 2 }
}

// export, list enabled, share, progress, status
type Export = [i32; 5];
const EXPORT: [Export; 5] = [
    [DISABLED,0,0,K,0], [INVISIBLE,0,0,1,1], [GONE,1,1,0,2],
    [ENABLED,1,0,0,3], [ENABLED,1,0,0,K],
];

fn restored(mask: i32) -> Export {
    let (pending, share, interrupted) = (mask & 1 != 0, mask & 2 != 0, mask & 4 != 0);
    let button = if pending { DISABLED } else if share { GONE } else { ENABLED };
    let text = if interrupted { 3 } else if share { 2 } else { 0 };
    [button, i32::from(!pending), i32::from(share), K, text]
}

// The scalar wire keeps the five presentation fields independent: restoration
// can preserve progress while reporting an interrupted write, or retain a
// pending picker while exposing a previously saved share URI.
const UI_MASK: i32 = 127;
const BUTTON_MASK: i32 = 3;
const LIST: i32 = 1 << 2;
const SHARE: i32 = 1 << 3;
const PROGRESS: i32 = 1 << 4;
const PICKER: i32 = 3 << 7;
const OFFERED: i32 = 1 << 7;
const LAUNCHED: i32 = 2 << 7;
const SAVED: i32 = 1 << 9;
const DRAFT: i32 = (1 << 10) - 1;

#[repr(i32)]
enum Effect {
    Ignore, Select, Pick, Share, Write, Publish, ReadBundle, SavePicker,
    PickerUnavailable,
}

fn bind(draft: i32, [button, list, share, progress, status]: Export) -> i32 {
    let progress = if progress == K { draft & PROGRESS } else { progress << 4 };
    let status = if status == K { draft & (3 << 5) } else { status << 5 };
    (draft & !UI_MASK) | button | (list << 2) | (share << 3) | progress | status
}

/// Pure, allocation-free export-screen reducer. Account rows, the selected
/// scope, document URIs, and immutable in-flight write payload stay on the OS
/// side. A picker offer cannot consume a result until the host launches it.
pub(super) fn export_step(mut draft: i32, event: i32, facts: i32) -> i32 {
    use Effect::*;
    if draft & !DRAFT != 0 || draft & PICKER == PICKER { return -1; }
    let offered = draft & PICKER == OFFERED;
    let launched = draft & PICKER == LAUNCHED;
    let effect = match event {
        0 if draft & LIST != 0 => Select,
        1 if draft & BUTTON_MASK == ENABLED && facts != 0 => {
            draft = bind((draft & !PICKER) | OFFERED, EXPORT[0]);
            Pick
        }
        2 if draft & SHARE != 0 && facts != 0 => Share,
        3 if offered || launched => {
            draft = (draft & !PICKER) | LAUNCHED;
            Ignore
        }
        4 if launched => {
            draft = bind(draft & !PICKER, EXPORT[1]);
            Write
        }
        5 if launched => {
            draft = bind(draft & !PICKER, EXPORT[4]);
            Publish
        }
        6 if offered || launched => {
            // Match the host's original separate publications: enable
            // controls, then show the failure to open the picker.
            draft = bind(draft & !PICKER, EXPORT[4]);
            PickerUnavailable
        }
        7 => { draft = bind(draft, EXPORT[2]); Publish }
        8 => { draft = bind(draft, EXPORT[3]); Publish }
        9 => { draft |= SAVED; if launched { SavePicker } else { Ignore } }
        10 if draft & SAVED == 0 => { draft |= SAVED; ReadBundle }
        11 if (0..8).contains(&facts) => {
            draft = (draft & !PICKER) | if facts & 1 != 0 { LAUNCHED } else { 0 };
            draft = bind(draft, restored(facts));
            Publish
        }
        0..=11 => Ignore,
        _ => return -1,
    };
    draft | (effect as i32) << 10
}
pub(super) fn table(which: i32) -> Option<Vec<i32>> {
    let mut out = Vec::new();
    match which {
        0 => {
            out.try_reserve_exact(374).ok()?;
            out.extend_from_slice(IMPORT.as_flattened());
            for mask in 0..8 { out.extend(selection(mask)); }
            for mask in 0..16 { out.extend(completion(mask)); }
            out.extend_from_slice(ROWS.as_flattened());
            // General settings: selected (bit 0), actually imported (bit 1).
            out.extend([1, 5, 2, 2]);
            out.extend((0..32).map(account));
        }
        1 => {
            out.try_reserve_exact(65).ok()?;
            out.extend_from_slice(EXPORT.as_flattened());
            for mask in 0..8 { out.extend(restored(mask)); }
        }
        _ => return None,
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::super::project;

    #[test]
    fn import_summary_priorities_and_retries() {
        let rows = project(1000, 0, &[]).unwrap();
        assert_eq!(rows.len(), 374);
        assert_eq!(rows[69], 10);
        assert_eq!(rows[79], 9);
        for (mask, expected) in [8,2,8,3,8,4,8,5,8,7,8,3,8,4,8,5].iter().enumerate() {
            assert_eq!(rows[169 + mask * 10], *expected);
        }
        assert_eq!(&rows[338..342], &[1,5,2,2]);
        for mask in 0..32 {
            let status = match mask {
                _ if mask % 2 != 0 => 5,
                _ if mask & 2 == 0 => 1,
                _ if mask & 4 != 0 => 4,
                _ if mask >= 8 => 3,
                _ => 2,
            };
            assert_eq!(rows[342 + mask], status);
        }
        assert!(project(1000, 2, &[]).is_none());
        assert!(project(1000, 0, &[1]).is_none());
    }

    #[test]
    fn export_requires_an_admitted_picker_and_consumes_it_once() {
        use super::{export_step, Effect, DRAFT, ENABLED, LIST, OFFERED, LAUNCHED, PICKER, PROGRESS, SHARE};
        let mut draft = ENABLED | LIST;
        let mut step = |event, facts| {
            let plan = export_step(draft, event, facts);
            draft = plan & DRAFT;
            (draft, plan >> 10)
        };
        assert_eq!(step(1, 0), (ENABLED | LIST, Effect::Ignore as i32));
        assert_eq!(step(0, 0).1, Effect::Select as i32);
        assert_eq!(step(1, 1), (OFFERED, Effect::Pick as i32));
        assert_eq!(step(0, 0).1, Effect::Ignore as i32);
        assert_eq!(step(4, 0), (OFFERED, Effect::Ignore as i32));
        assert_eq!(step(5, 0), (OFFERED, Effect::Ignore as i32));
        assert_eq!(step(3, 0), (LAUNCHED, Effect::Ignore as i32));
        let (writing, effect) = step(4, 0);
        assert_eq!(effect, Effect::Write as i32);
        assert_eq!(writing & (PICKER | PROGRESS), PROGRESS);
        assert_eq!(step(4, 0), (writing, Effect::Ignore as i32));
        let (complete, effect) = step(7, 0);
        assert_eq!(effect, Effect::Publish as i32);
        assert_eq!(complete & (PROGRESS | SHARE), SHARE);
        assert_eq!(step(2, 1).1, Effect::Share as i32);
        assert_eq!(step(2, 0).1, Effect::Ignore as i32);
    }

    #[test]
    fn export_pending_write_restore_and_picker_unavailable_stay_separate() {
        use super::{export_step, Effect, DRAFT, ENABLED, LIST, LAUNCHED, SAVED};
        let initial = ENABLED | LIST;
        assert_eq!(export_step(initial, 10, 0), initial | SAVED | ((Effect::ReadBundle as i32) << 10));
        assert_eq!(export_step(initial | SAVED, 10, 0), initial | SAVED);
        let restored = export_step(initial | SAVED, 11, 5);
        let waiting = SAVED | LAUNCHED | (3 << 5);
        assert_eq!(restored, waiting | ((Effect::Publish as i32) << 10));
        assert_eq!(export_step(restored & DRAFT, 9, 0), waiting | ((Effect::SavePicker as i32) << 10));
        let cancel = export_step(waiting, 5, 0);
        assert_eq!(cancel & DRAFT, initial | SAVED | (3 << 5));
        let missing = export_step(LAUNCHED, 6, 0);
        assert_eq!(missing, initial | ((Effect::PickerUnavailable as i32) << 10));
        assert_eq!(export_step(initial, 8, 0) & DRAFT, initial | (3 << 5));
        // Fresh recreation can restore interrupted status without replaying the write.
        assert_eq!(export_step(initial, 11, 4) & DRAFT, initial | (3 << 5));
    }

    #[test]
    fn restore_preserves_interrupted_and_pending_independently_of_share() {
        let rows = project(1000, 1, &[]).unwrap();
        assert_eq!(rows.len(), 65);
        assert_eq!(&rows[25..], &[
            1,1,0,-1,0, 0,0,0,-1,0, 3,1,1,-1,2, 0,0,1,-1,2,
            1,1,0,-1,3, 0,0,0,-1,3, 3,1,1,-1,3, 0,0,1,-1,3,
        ]);
    }
}
