//! In-memory attachment effects for one outer account transaction. This does
//! not own filesystem paths, locks, JVM references, or the SQLite handle.
use alloc::{collections::{BTreeMap, btree_map::Entry}, vec::Vec};
pub const WINDOW: usize = 128;

#[derive(Default)]
struct Ordered {
    positions: BTreeMap<i64, usize>,
    effects: Vec<[i64; 2]>,
}

impl Ordered {
    fn record(&mut self, id: i64, callback: i32) -> bool {
        match self.positions.entry(id) {
            Entry::Vacant(slot) => {
                slot.insert(self.effects.len());
                self.effects.push([id, i64::from(callback)]);
                true
            }
            // Legacy putIfAbsent treats a null callback as vacant without moving its row.
            Entry::Occupied(slot) if self.effects[*slot.get()][1] < 0 => {
                self.effects[*slot.get()][1] = i64::from(callback);
                true
            }
            Entry::Occupied(_) => false,
        }
    }
}

#[derive(Default)]
enum Phase {
    #[default]
    Recording,
    Drain { committed: bool, next: usize },
    Finished,
}

#[derive(Debug, PartialEq, Eq)]
pub struct OutOfPhase;

#[derive(Default)]
pub struct Effects {
    retired: Ordered,
    copied: Ordered,
    high_water: Option<i64>,
    pin: i64,
    phase: Phase,
}

impl Effects {
    pub fn record(&mut self, id: i64, retire: bool, callback: i32) -> Result<bool, OutOfPhase> {
        if !matches!(self.phase, Phase::Recording) { return Err(OutOfPhase); }
        Ok(if retire {
            // Preserve the zero SQL floor even for signed legacy row IDs.
            // An existing zero floor still forces explicit ID allocation.
            self.high_water = Some(self.high_water.unwrap_or(0).max(id));
            self.retired.record(id, callback)
        } else {
            self.copied.record(id, callback)
        })
    }

    pub fn high_water(&self) -> Option<i64> { self.high_water }

    pub fn pin(&mut self, replacement: i64) -> Result<i64, OutOfPhase> {
        if !matches!(self.phase, Phase::Recording) { return Err(OutOfPhase); }
        // Zero observes the chain. Publish only after the row update.
        if replacement > 0 { self.pin = replacement; }
        Ok(self.pin)
    }

    /// The first fetch follows a definite SQL end and seals the chosen lane.
    /// Consume the exact next window before copying it; a failed delivery or
    /// callback must close the journal rather than replay an admitted window.
    pub fn advance(
        &mut self, committed: bool, offset: usize, copy: &mut [[i64; 2]; WINDOW],
    ) -> Result<(usize, bool), OutOfPhase> {
        match self.phase {
            Phase::Recording if offset == 0 => (),
            Phase::Drain { committed: lane, next } if lane == committed && next == offset => (),
            _ => return Err(OutOfPhase),
        }
        let entries = if committed { &self.retired.effects } else { &self.copied.effects };
        let remaining = entries.get(offset..).ok_or(OutOfPhase)?;
        let count = remaining.len().min(WINDOW);
        let more = count < remaining.len();
        self.phase = if more { Phase::Drain { committed, next: offset + count } } else { Phase::Finished };
        copy[..count].copy_from_slice(&remaining[..count]);
        Ok((count, more))
    }

}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn first_registration_is_stable_and_lanes_are_separate() {
        let mut effects = Effects::default();
        assert_eq!(effects.record(20, true, 0), Ok(true));
        assert_eq!(effects.record(-4, true, 1), Ok(true));
        assert_eq!(effects.record(20, true, 2), Ok(false));
        assert_eq!(effects.record(20, false, 2), Ok(true));
        assert_eq!(effects.record(1, false, 3), Ok(true));
        assert_eq!(effects.record(20, false, 4), Ok(false));
        assert_eq!(effects.retired.effects, [[20, 0], [-4, 1]]);
        assert_eq!(effects.copied.effects, [[20, 2], [1, 3]]);
        assert_eq!(effects.high_water(), Some(20));
    }

    #[test]
    fn null_cleanup_keeps_order_and_can_be_replaced_once() {
        let mut effects = Effects::default();
        assert_eq!(effects.record(5, false, -1), Ok(true));
        assert_eq!(effects.record(2, false, 0), Ok(true));
        assert_eq!(effects.copied.effects, [[5, -1], [2, 0]]);
        assert_eq!(effects.record(5, false, 1), Ok(true));
        assert_eq!(effects.record(5, false, 2), Ok(false));
        let mut copy = [[0; 2]; WINDOW];
        assert_eq!(effects.advance(false, 0, &mut copy), Ok((2, false)));
        assert_eq!(copy[..2], [[5, 1], [2, 0]]);
    }

    #[test]
    fn explicit_id_floor_and_pin_are_not_inferred_from_copy_state() {
        let mut effects = Effects::default();
        assert_eq!(effects.record(i64::MAX, false, 0), Ok(true));
        assert_eq!(effects.high_water(), None);
        assert_eq!(effects.record(i64::MIN, true, 1), Ok(true));
        assert_eq!(effects.high_water(), Some(0));
        assert_eq!(effects.record(i64::MAX, true, 2), Ok(true));
        assert_eq!(effects.high_water(), Some(i64::MAX));
        assert_eq!(effects.pin(0), Ok(0));
        assert_eq!(effects.pin(91), Ok(91));
        assert_eq!(effects.pin(0), Ok(91));
        assert_eq!(effects.pin(105), Ok(105));
        assert_eq!(effects.pin(0), Ok(105));
        assert_eq!(Effects::default().pin(0), Ok(0));
    }

    #[test]
    fn multiwindow_cleanup_freezes_lane_and_consumes_exact_cursor_once() {
        let mut effects = Effects::default();
        for row in 0..257 {
            assert_eq!(effects.record(row, true, row as i32), Ok(true));
        }
        assert_eq!(effects.record(37, false, 257), Ok(true));
        assert_eq!(effects.pin(17), Ok(17));
        let mut copy = [[0; 2]; WINDOW];
        assert_eq!(effects.advance(true, 1, &mut copy), Err(OutOfPhase));
        assert_eq!(effects.advance(true, 0, &mut copy), Ok((128, true)));
        assert_eq!(copy[127], [127, 127]);
        assert_eq!(effects.record(1000, true, 1000), Err(OutOfPhase));
        assert_eq!(effects.pin(0), Err(OutOfPhase));
        assert_eq!(effects.pin(99), Err(OutOfPhase));
        assert_eq!(effects.advance(true, 0, &mut copy), Err(OutOfPhase));
        assert_eq!(effects.advance(false, 128, &mut copy), Err(OutOfPhase));
        assert_eq!(effects.advance(true, 129, &mut copy), Err(OutOfPhase));
        assert_eq!(copy[127], [127, 127]);
        assert_eq!(effects.advance(true, 128, &mut copy), Ok((128, true)));
        assert_eq!(copy[0], [128, 128]);
        assert_eq!(effects.advance(true, 256, &mut copy), Ok((1, false)));
        assert_eq!(copy[0], [256, 256]);
        assert_eq!(effects.advance(true, 256, &mut copy), Err(OutOfPhase));
        assert_eq!(effects.advance(true, 257, &mut copy), Err(OutOfPhase));
        assert_eq!(effects.advance(false, 0, &mut copy), Err(OutOfPhase));
    }

    #[test]
    fn empty_lane_is_a_definite_completed_drain() {
        let mut effects = Effects::default();
        assert_eq!(effects.record(5, false, 0), Ok(true));
        let mut copy = [[7; 2]; WINDOW];
        assert_eq!(effects.advance(true, 0, &mut copy), Ok((0, false)));
        assert_eq!(copy[0], [7, 7]);
        assert_eq!(effects.record(6, true, 1), Err(OutOfPhase));
        assert_eq!(effects.advance(false, 0, &mut copy), Err(OutOfPhase));
    }
}
