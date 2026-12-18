//! Optimistic list state for one account. No database or delivery operation
//! is authorized here. Tickets are unique for the lifetime of their owner.
use alloc::{collections::{BTreeMap, BTreeSet}, vec::Vec};

#[derive(Default)]
pub struct Overlay {
    // (thread, row, field) -> (ticket, value). A newer intent supersedes an
    // older one permanently; releasing it must not resurrect an older value.
    flags: BTreeMap<(bool, i64, i32), (i64, bool)>,
    hidden: BTreeMap<i64, i64>,
    moves: BTreeSet<(i64, i64, i64)>,
    deletions: BTreeSet<(i64, i64, i64, i64, Vec<u16>)>,
}

pub const HIDE: i32 = -1;
pub const UNHIDE: i32 = -2;
pub const MOVE: i32 = -3;
pub const DELETE: i32 = -4;
pub const RELEASE: i32 = -5;

impl Overlay {
    pub fn has_deletions(&self) -> bool { !self.deletions.is_empty() }

    pub fn is_empty(&self) -> bool {
        self.flags.is_empty() && self.hidden.is_empty() && self.moves.is_empty() && self.deletions.is_empty()
    }

    // A flag uses (field << 2) | (thread << 1) | value. All fields, including
    // those not rendered in the inbox, can be queried by the pending writer.
    pub fn change(&mut self, ticket: i64, op: i32, rows: &[i64], labels: Vec<Vec<u16>>) -> Option<()> {
        if ticket <= 0 || (op != DELETE && !labels.is_empty()) { return None; }
        match op {
            RELEASE if rows.is_empty() => {
                self.flags.retain(|_, (owner, _)| *owner != ticket);
                self.moves.retain(|row| row.2 != ticket);
                self.deletions.retain(|row| row.3 != ticket);
            }
            HIDE | UNHIDE | MOVE if rows.len() % 2 == 0 => {
                for pair in rows.chunks_exact(2) {
                    let (id, folder) = (pair[0], pair[1]);
                    if op == MOVE { self.moves.insert((id, folder, ticket)); }
                    else if op == HIDE { self.hidden.insert(id, folder); }
                    else if self.hidden.get(&id) == Some(&folder) { self.hidden.remove(&id); }
                }
            }
            DELETE if labels.len().checked_mul(3)? == rows.len() => {
                for (key, uid) in rows.chunks_exact(3).zip(labels) {
                    self.deletions.insert((key[0], key[1], key[2], ticket, uid));
                }
            }
            code if code >= 0 => {
                for &id in rows {
                    self.flags.insert((code & 2 != 0, id, code >> 2), (ticket, code & 1 != 0));
                }
            }
            _ => return None,
        }
        Some(())
    }

    fn flag(&self, thread: bool, id: i64, field: i32) -> Option<bool> {
        self.flags.get(&(thread, id, field)).map(|entry| entry.1)
    }

    // A single snapshot for the complete rendered row: -1 hidden, 0 unchanged,
    // otherwise four two-bit lanes (unset/false/true). A message overrides its thread.
    // Positive and zero modes inspect one flag without applying fallback.
    pub fn query(&self, mode: i32, id: i64, thread: i64, folder: i64, generation: i64, uid: &[u16]) -> i32 {
        let lane = |flag: bool| 1 + i32::from(flag);
        if mode >= 0 {
            return self.flag(mode & 1 != 0, id, mode >> 1).map_or(0, lane);
        }
        if self.hidden.get(&id) == Some(&folder)
            || self.moves.range((id, folder, 1)..=(id, folder, i64::MAX)).next().is_some()
        {
            return -1;
        }
        // Legacy controller suppression excludes staged deletions.
        if mode == -1 { return 0; }
        let start = (id, folder, generation, 1, Vec::new());
        if self.deletions.range(start..).take_while(|row| (row.0, row.1, row.2) == (id, folder, generation))
            .any(|row| row.4.as_slice() == uid)
        {
            return -1;
        }
        if self.flags.is_empty() { return 0; }
        let mut bits = 0;
        for field in 0..4 {
            let value = self.flag(false, id, field).or_else(|| self.flag(true, thread, field));
            bits |= value.map_or(0, lane) << (field * 2);
        }
        bits
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec;

    #[test]
    fn newer_completion_does_not_revive_old_values() {
        let mut state = Overlay::default();
        state.change(1, 3, &[90], vec![]).unwrap(); // seen by thread
        state.change(2, 0, &[7, 8], vec![]).unwrap();
        state.change(3, 0, &[7], vec![]).unwrap();
        state.change(4, 5, &[7], vec![]).unwrap(); // flagged on row
        let read = |state: &Overlay| state.query(-2, 7, 90, 2, 99, &[1]);
        assert_eq!(read(&state), 1 | (2 << 2));
        state.change(3, RELEASE, &[], vec![]).unwrap();
        assert_eq!(read(&state), 2 | (2 << 2));
        assert_eq!(state.query(0, 8, 0, 0, 0, &[]), 1);
    }

    #[test]
    fn overlapping_deletions_bind_the_exact_generation_and_utf16_uid() {
        let mut state = Overlay::default();
        for ticket in [1, 2] {
            state.change(ticket, DELETE, &[7, 2, 99], vec![vec![0xd800, 1]]).unwrap();
        }
        state.change(1, RELEASE, &[], vec![]).unwrap();
        assert_eq!(state.query(-1, 7, 0, 2, 99, &[0xd800, 1]), 0);
        assert_eq!(state.query(-2, 7, 0, 2, 99, &[0xd800, 1]), -1);
        assert_eq!(state.query(-2, 7, 0, 2, 99, &[0xfffd, 1]), 0);
        assert_eq!(state.query(-2, 7, 0, 2, 100, &[0xd800, 1]), 0);
        assert_eq!(state.query(-2, 7, 0, 3, 99, &[0xd800, 1]), 0);
        state.change(2, RELEASE, &[], vec![]).unwrap();
        assert!(state.is_empty());
    }
}
