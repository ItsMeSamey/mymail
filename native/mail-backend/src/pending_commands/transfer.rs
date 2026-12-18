//! Local selection and remote journaling share one transfer policy. Server
//! identifiers, messages, and provider handles never cross the host boundary.
use alloc::collections::BTreeSet;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Flavor { Move, Copy, MoveRead }

impl Flavor {
    pub fn from_wire(v: i32) -> Option<Self> {
        match v { 0 => Some(Self::Move), 1 => Some(Self::Copy), 2 => Some(Self::MoveRead), _ => None }
    }

    /// Detached state or an incomplete receipt cannot authorize a second move.
    pub fn resume(self, j: Journal) -> Resume {
        if j.held || (j.started && !j.has_map) { return Resume::Hold; }
        if j.without_map {
            return if j.has_map && !j.has_targets { Resume::Clean } else { Resume::Hold };
        }
        if j.has_map {
            if !j.same_sources || !j.unique_targets || j.validity <= 0 { return Resume::Hold; }
            if self == Self::MoveRead && j.has_targets { return Resume::Flag; }
            return Resume::Adopt;
        }
        match self {
            Self::Move => Resume::Move,
            Self::Copy => Resume::Copy,
            Self::MoveRead => Resume::MoveRead,
        }
    }

    /// Bit 0: destination, bit 1: source. Store observers still receive a
    /// notification even when the counters themselves cannot have changed.
    pub fn publication(self, unread: bool, starred: bool) -> i32 {
        if !unread && !starred { 0 } else if self == Self::Copy { 1 } else { 3 }
    }
}

#[derive(Clone, Copy, Default)]
pub struct Journal {
    pub held: bool,
    pub started: bool,
    pub without_map: bool,
    pub has_map: bool,
    pub same_sources: bool,
    pub unique_targets: bool,
    pub has_targets: bool,
    pub validity: i64,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[repr(i32)]
pub enum Resume { Hold, Clean, Adopt, Flag, Move, Copy, MoveRead }

/// Compact [root, thread] pairs in place, preserving first selection order.
/// Query each conversation once, even if multiple selected rows belong to it.
pub fn roots(rows: &mut [i64]) -> Option<usize> {
    if rows.len() % 2 != 0 { return None; }
    let mut seen = BTreeSet::new();
    let mut written = 0;
    for i in (0..rows.len()).step_by(2) {
        let root = if rows[i] == -1 { rows[i + 1] } else { rows[i] };
        if seen.insert(root) {
            rows[written] = root;
            written += 1;
        }
    }
    Some(written)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn journal_recovery_never_reissues_a_started_transfer() {
        for f in [Flavor::Move, Flavor::Copy, Flavor::MoveRead] {
            let mut j = Journal { started: true, ..Journal::default() };
            assert_eq!(f.resume(j), Resume::Hold);
            j.has_map = true;
            j.without_map = true;
            assert_eq!(f.resume(j), Resume::Clean);
            j.held = true;
            assert_eq!(f.resume(j), Resume::Hold);
            j.held = false;
            j.without_map = false;
            j.has_targets = true;
            j.same_sources = true;
            j.validity = 22;
            assert_eq!(f.resume(j), Resume::Hold);
            j.unique_targets = true;
            assert_eq!(f.resume(j), if f == Flavor::MoveRead { Resume::Flag } else { Resume::Adopt });
            j.validity = 0;
            assert_eq!(f.resume(j), Resume::Hold);
        }
    }

    #[test]
    fn publication_and_order() {
        assert_eq!(Flavor::Copy.publication(false, true), 1);
        assert_eq!(Flavor::Move.publication(false, true), 3);
        assert_eq!(Flavor::MoveRead.publication(false, false), 0);
        let mut rows = [-1, 42, 42, 15, 9, 10, -1, 9, 3, 7];
        assert_eq!(roots(&mut rows), Some(3));
        assert_eq!(&rows[..3], &[42, 9, 3]);
    }
}
