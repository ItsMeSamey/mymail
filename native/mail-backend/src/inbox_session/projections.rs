//! The idle preparer only sees published positions and equality facts. Android
//! retains the actual mailbox references, rendering style, revision and files.
const MAX: usize = 12;
const MASK: u32 = (1 << MAX) - 1;

pub fn positions(count: i32, visible: &[i32]) -> ([i32; MAX], usize) {
    let mut out = [0; MAX];
    let mut n = 0;
    for i in visible.iter().copied().filter(|i| (0..count).contains(i)) {
        if !out[..n].contains(&i) {
            out[n] = i;
            n += 1;
            if n == 2 { break; }
        }
    }
    for i in (0..count.min(8)).chain((count.saturating_sub(2).max(0))..count) {
        if !out[..n].contains(&i) {
            out[n] = i;
            n += 1;
        }
    }
    (out, n)
}

/// Completed slots occupy the low twelve bits. A successful write additionally
/// sets the corresponding bit in the next twelve. Neither bit proves freshness.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Ledger(u32);

impl Ledger {
    pub fn from_bits(bits: u32) -> Option<Self> {
        let written = bits >> MAX;
        (written & !(bits & MASK) == 0).then_some(Self(bits))
    }

    pub fn bits(self) -> u32 { self.0 }

    /// One nibble per distinct new candidate: 0 for new, 1..12 for its
    /// previous slot. Host equality includes account, UID, row, date and style
    /// override. Global palette/config/epoch changes invalidate every slot.
    pub fn rebind(
        self, count: usize, mapping: u64, same_list: bool, same_style: bool, active: bool, checked: bool,
    ) -> Option<Admission> {
        if count > MAX || mapping >> (4 * count) != 0 { return None; }
        let mut next = 0;
        let mut seen = 0;
        for i in 0..count {
            let slot = ((mapping >> (4 * i)) & 15) as usize;
            if slot > MAX || (same_list && slot != i + 1) { return None; }
            if slot == 0 { continue; }
            let prior = 1 << (slot - 1);
            if seen & prior != 0 { return None; }
            seen |= prior;
            if same_style {
                next |= ((self.0 >> (slot - 1)) & (1 | (1 << MAX))) << i;
            }
        }
        let all = (1 << count) - 1;
        if same_list && same_style && (active || (checked && next & MASK == all)) {
            return Some(Admission::Skip);
        }
        Some(Admission::Query(Self(next)))
    }

    /// Probe only previously written rows on natural membership changes.
    /// A quota eviction on an unchanged list never starts a refill loop.
    pub fn inspect(
        self, earlier: Self, available: u32, different: u32, changed: bool, prune_changed: bool,
    ) -> Inspection {
        let revised = self.0 & different & MASK;
        Inspection {
            prune: prune_changed || revised != 0,
            keep: available & MASK & !revised,
            probe: if changed { earlier.0 >> MAX } else { 0 },
            revised,
        }
    }

    /// Called after disk I/O, against the current ledger (resume can clear it
    /// during suspension). A missing source is acknowledged when visited, not
    /// here: an interruption before that slot must leave it pending.
    pub fn refresh(self, revised: u32, evicted: u32) -> Self {
        let dirty = (revised | evicted) & MASK;
        Self(self.0 & !(dirty | (dirty << MAX)))
    }
}

#[derive(Debug, PartialEq, Eq)]
pub enum Admission { Skip, Query(Ledger) }

pub struct Inspection {
    pub prune: bool,
    pub keep: u32,
    pub probe: u32,
    pub revised: u32,
}

#[cfg(test)]
mod tests {
    use super::{Admission, Ledger, MAX, positions};

    #[test]
    fn bounded_visible_head_and_tail() {
        let (out, n) = positions(i32::MAX, &[-1, 91, 91, 89, 99]);
        assert_eq!(n, MAX);
        assert_eq!(out, [91, 89, 0, 1, 2, 3, 4, 5, 6, 7, i32::MAX - 2, i32::MAX - 1]);
        for count in 0..12 {
            let (out, n) = positions(count, &[8, 9, 8]);
            assert_eq!(n, count as usize);
            for i in 0..count { assert!(out[..n].contains(&i)); }
        }
    }

    #[test]
    fn reorder_retains_both_receipts_but_never_across_style_change() {
        let old = Ledger(0b101 | (0b100 << MAX));
        assert_eq!(old.rebind(3, 0x103, false, true, true, true),
            Some(Admission::Query(Ledger(0b101 | (1 << MAX)))));
        assert_eq!(old.rebind(3, 0x321, true, false, true, true), Some(Admission::Query(Ledger(0))));
        assert_eq!(old.rebind(3, 0x321, true, true, false, true), Some(Admission::Query(old)));
        assert_eq!(old.rebind(3, 0x321, true, true, true, false), Some(Admission::Skip));
        assert_eq!(Ledger(7).rebind(3, 0x321, true, true, false, true), Some(Admission::Skip));
        assert_eq!(old.rebind(3, 0x323, false, true, false, true), None);
        assert!(Ledger::from_bits(1 << MAX).is_none());
    }

    #[test]
    fn availability_revision_and_quota_eviction_are_independent() {
        let previous = Ledger(0b1111 | (0b1100 << MAX));
        // New body, removed body, unchanged write, replaced write, unseen.
        let scan = previous.inspect(previous, 0b11101, 0b11011, false, false);
        assert!(scan.prune);
        assert_eq!(scan.keep, 0b10100);
        assert_eq!(scan.probe, 0);
        assert_eq!(scan.revised, 0b01011);
        assert_eq!(previous.refresh(scan.revised, 0), Ledger(4 | (4 << MAX)));
        let moved = previous.inspect(previous, 0b11101, 0b11011, true, true);
        assert_eq!(moved.probe, 0b1100);
        assert_eq!(previous.refresh(moved.revised, 4), Ledger::default());
        assert_eq!(Ledger::default().refresh(moved.revised, 0), Ledger::default());
    }
}
