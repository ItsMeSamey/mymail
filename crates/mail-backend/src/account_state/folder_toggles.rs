//! Optimistic folder settings. A bit each for top group, sync, notifications,
//! push and visibility. The writer owns ordering and opaque request identity.
const ALL: i32 = 0b1_1111;

pub struct Draft {
    stored: i32,
    pending: i32,
    shown: i32,
}

#[derive(Default)]
pub struct Effects {
    pub rebind: bool,
    pub notify_failure: bool,
    pub retire_owner: bool,
}

impl Draft {
    pub fn restore(stored: i32, pending: i32, shown: i32) -> Option<Self> {
        if (stored | pending | shown) & !ALL != 0 || (stored ^ shown) & !pending != 0 {
            return None;
        }
        Some(Self { stored, pending, shown })
    }

    pub fn shown(&self) -> i32 { self.shown }

    /// A repeated value is still a new edit with its own completion.
    pub fn edit(&mut self, slot: i32, checked: bool) -> Option<()> {
        if !(0..5).contains(&slot) { return None; }
        let bit = 1 << slot;
        self.pending |= bit;
        self.shown = (self.shown & !bit) | if checked { bit } else { 0 };
        Some(())
    }

    /// A stale completion may refresh other settings, never release a newer
    /// edit or report its own failure. Missing data keeps the last snapshot.
    pub fn reconcile(&mut self, reload: Option<i32>, completion: Option<(i32, bool, bool)>) -> Option<Effects> {
        let stored = reload.unwrap_or(self.stored);
        if stored & !ALL != 0 { return None; }
        let mut effects = Effects::default();
        if let Some((slot, current, saved)) = completion {
            if !(0..5).contains(&slot) { return None; }
            if current {
                let bit = 1 << slot;
                if self.pending & bit == 0 { return None; }
                self.pending &= !bit;
                effects.retire_owner = true;
                effects.notify_failure = !saved;
            }
        }
        let next = (self.shown & self.pending) | (stored & !self.pending);
        effects.rebind = next != self.shown || effects.notify_failure;
        self.stored = stored;
        self.shown = next;
        Some(effects)
    }
}

/// Apply one event transactionally in a host-owned scratch frame.
pub(crate) fn apply_frame(frame: &mut [i32]) -> Option<()> {
    let [stored, pending, shown, event, slot, value, current, snapshot, _] =
        <[i32; 9]>::try_from(&*frame).ok()?;
    let mut draft = Draft::restore(stored, pending, shown)?;
    let flag = |word| match word { 0 => Some(false), 1 => Some(true), _ => None };
    let effects = match event {
        0 if slot == 0 && value == 0 && current == 0 => draft.reconcile(Some(snapshot), None)?,
        1 if snapshot == -1 && current == 0 => {
            draft.edit(slot, flag(value)?)?;
            Effects::default()
        }
        2 => draft.reconcile((snapshot != -1).then_some(snapshot),
            Some((slot, flag(current)?, flag(value)?)))?,
        _ => return None,
    };
    frame[..3].copy_from_slice(&[draft.stored, draft.pending, draft.shown()]);
    frame[8] = i32::from(effects.rebind)
        | (i32::from(effects.notify_failure) << 1)
        | (i32::from(effects.retire_owner) << 2);
    Some(())
}
