//! Serial reader pager. The host holds immutable page/fragment handles and
//! computes platform diffs. No process-global state or native handle lifetime.
use alloc::vec::Vec;
pub mod gesture;
pub mod leases;
pub mod navigation;

pub const SUBMIT: i32 = 1;
pub const SELECT: i32 = 2;
pub const DRAG: i32 = 3;
pub const IDLE: i32 = 4;
pub const CLOSE: i32 = 5;
pub const RESULT: i32 = 6;

pub mod preparation;
pub mod selected_preparation;
pub mod idle;

// Low nibble: one-shot effects. Next nibble: persistent state. The remaining
// 56 bits identify a worker generation for the lifetime of this view.
const CANCEL: u64 = 1;
const MOUNT: u64 = 2;
const DIRECT: u64 = 3;
const DIFF: u64 = 4;
const COMMIT: u64 = 5;
const RELEASE: u64 = 6;
const FORGET: u64 = 8;
const SCROLLING: u64 = 16;
const PENDING: u64 = 32;
const CLOSED: u64 = 64;

#[derive(Clone, Copy, Default)]
pub struct Snapshot {
    pub requested: bool,
    pub applied: bool,
    pub exact: bool,
    pub fresh: bool,
    pub present: bool,
}

pub fn step(owner: u64, event: i32, ticket: u64, ids_current: bool, view: Snapshot) -> u64 {
    let state = owner & !15;
    let generation = state >> 8;
    let scrolling = state & SCROLLING != 0;
    if state & CLOSED != 0 || event == CLOSE || !(SUBMIT..=RESULT).contains(&event) {
        return (generation << 8) | CLOSED | FORGET | RELEASE;
    }
    if event == RESULT {
        if state & PENDING == 0 || ticket != generation { return state; }
        if ids_current { return (state & !PENDING) | COMMIT; }
        // A newly owned fragment ID invalidates the entire computed mapping.
    }
    if (event == DRAG && scrolling) || (event == IDLE && !scrolling) {
        return state;
    }
    let Some(mut next) = (generation << 8).checked_add(256) else {
        return (generation << 8) | CLOSED | FORGET | RELEASE;
    };
    if event == DRAG || (scrolling && event != IDLE) { next |= SCROLLING; }
    // A retained message outside the filter can now leave the pager.
    let forget = event == SELECT && !view.exact;
    if forget { next |= FORGET; }
    if next & SCROLLING != 0 || !view.requested || (view.applied && !forget) {
        return next | CANCEL;
    }
    if view.fresh {
        return next | if view.present { MOUNT } else { DIRECT };
    }
    next | PENDING | DIFF
}

/// Return source positions, with -1 denoting the retained or standalone page.
/// None means reuse the incoming snapshot. Flags are full-equality proofs,
/// never a hash: bit 0 = same storage ID, bit 1 = same reader reference.
pub fn pages(position: i32, previous: Option<i32>, standalone: bool, facts: Option<&[i8]>)
    -> Result<Option<Vec<i32>>, alloc::collections::TryReserveError>
{
    if position >= 0 && facts.is_none() { return Ok(None); }
    let mut order = Vec::new();
    if position < 0 && (facts.is_none() || (standalone && previous.is_none())) {
        order.try_reserve_exact(1)?;
        order.push(-1);
        return Ok(Some(order));
    }
    let rows = facts.unwrap_or_default();
    order.try_reserve_exact(rows.len() + (position < 0) as usize)?;
    for (index, flags) in rows.iter().copied().enumerate() {
        if position >= 0 && flags & 2 != 0 {
            order.push(-1);
        } else if flags & 1 == 0 {
            order.push(index as i32);
        }
    }
    if position < 0 {
        let index = (previous.unwrap_or(0).max(0) as usize).min(order.len());
        order.insert(index, -1);
    }
    Ok(Some(order))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stale_reorders_cannot_reclaim_a_dragged_or_retired_view() {
        let v = Snapshot { requested: true, ..Snapshot::default() };
        let first = step(0, SUBMIT, 0, true, v);
        let drag = step(first, DRAG, 0, true, v);
        assert_eq!(drag & 7, CANCEL);
        let stale = step(drag, RESULT, first >> 8, true, v);
        assert_eq!(stale & 7, 0);
        let queued = step(stale, SUBMIT, 0, true, v);
        let resumed = step(queued, IDLE, 0, true, v);
        assert_eq!(resumed & 7, DIFF);
        let retry = step(resumed, RESULT, resumed >> 8, false, v);
        assert_eq!(retry & 7, DIFF);
        assert_ne!(retry >> 8, resumed >> 8);
        let late = step(retry, RESULT, resumed >> 8, true, v);
        assert_eq!(late & 7, 0);
        let accepted = step(late, RESULT, retry >> 8, true, v);
        assert_eq!(accepted & 7, COMMIT);
        assert_eq!(step(accepted, RESULT, retry >> 8, true, v) & 7, 0);
        let closed = step(retry, CLOSE, 0, true, v);
        assert_eq!(step(closed, RESULT, retry >> 8, true, v) & 7, RELEASE);
    }

    #[test]
    fn first_mount_is_synchronous_and_a_retained_page_leaves_on_selection() {
        let mut v = Snapshot { requested: true, fresh: true, ..Snapshot::default() };
        assert_eq!(step(0, SUBMIT, 0, true, v) & 7, DIRECT);
        v.present = true;
        assert_eq!(step(0, SUBMIT, 0, true, v) & 7, MOUNT);
        v.fresh = false;
        v.applied = true;
        assert_eq!(step(0, SELECT, 0, true, v) & 15, FORGET | DIFF);
        v.exact = true;
        assert_eq!(step(0, SELECT, 0, true, v) & 15, CANCEL);
        assert_eq!(pages(0, None, false, None).unwrap(), None);
        assert_eq!(pages(-1, None, true, Some(&[0, 0])).unwrap().unwrap(), [-1]);
        assert_eq!(pages(-1, Some(20), false, Some(&[0, 1])).unwrap().unwrap(), [0, -1]);
        assert_eq!(pages(1, None, true, Some(&[0, 2, 1])).unwrap().unwrap(), [0, -1]);
    }
}
