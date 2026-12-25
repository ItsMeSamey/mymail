//! Scroll state is relative to a message row, not the host's adapter positions.
//! The host measures decorated row tops (including margins) relative to the
//! padded viewport start and applies the resolved position after layout.

use alloc::collections::BTreeMap;
use core::ops::RangeInclusive;

use super::identity::{Row, RowIdentity};

/// The live Android viewport follows a prepend only from the exact top.
/// AndroidX must remain authoritative during animation prelayout, explicit
/// positioning, hierarchy restoration, or while a live child has focus.
pub fn pin_start(
    top: bool, prelayout: bool, restoring: bool, count: i32, children: i32,
    target: i32, focused: i32, removed: bool,
) -> bool {
    let visible = 0..count;
    top && !prelayout && !restoring && count > 0 && children > 0 &&
        !visible.contains(&target) && (removed || !visible.contains(&focused))
}

#[test]
fn prepend_does_not_override_a_live_anchor() {
    assert!(pin_start(true, false, false, 8, 3, -1, -1, false));
    assert!(!pin_start(false, false, false, 8, 3, -1, -1, false));
    assert!(!pin_start(true, true, false, 8, 3, -1, -1, false));
    assert!(!pin_start(true, false, true, 8, 3, -1, -1, false));
    assert!(!pin_start(true, false, false, 8, 3, 4, -1, false));
    assert!(!pin_start(true, false, false, 8, 3, -1, 2, false));
    assert!(pin_start(true, false, false, 8, 3, -1, 2, true));
    assert!(pin_start(true, false, false, 8, 3, -1, 8, false));
    assert!(!pin_start(true, false, false, 0, 3, -1, -1, false));
    assert!(!pin_start(true, false, false, 8, 0, -1, -1, false));
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ScrollPosition {
    pub index: usize,
    /// Signed decorated top in physical pixels relative to the viewport start.
    pub offset_px: i32,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ScrollAnchor {
    pub identity: RowIdentity,
    pub position: ScrollPosition,
}

impl ScrollAnchor {
    pub fn capture(rows: &[Row], index: usize, offset_px: i32) -> Option<Self> {
        Some(Self {
            identity: rows.get(index)?.identity.clone(),
            position: ScrollPosition { index, offset_px },
        })
    }

    /// Resolve a saved anchor within the same list scope. If the exact message
    /// is no longer present, retain its visual slot (clamped to the current list).
    pub fn resolve(&self, rows: &[Row]) -> Option<ScrollPosition> {
        let last = rows.len().checked_sub(1)?;
        let index = index_of(rows, &self.identity, self.position.index)
            .unwrap_or(self.position.index.min(last));
        Some(ScrollPosition {
            index,
            ..self.position
        })
    }

    /// Resolve against a replacement snapshot. If the anchor was removed, use
    /// the nearest old neighbor that still exists, favoring the successor when
    /// equally close. If the old snapshot is unavailable or none of its rows
    /// survive, fall back to the clamped slot. Do not apply across list scopes.
    pub fn remap(&self, previous_rows: &[Row], rows: &[Row]) -> Option<ScrollPosition> {
        let last = rows.len().checked_sub(1)?;
        let index = index_of(rows, &self.identity, self.position.index)
            .or_else(|| self.surviving_neighbor(previous_rows, rows))
            .unwrap_or(self.position.index.min(last));
        Some(ScrollPosition {
            index,
            ..self.position
        })
    }

    fn surviving_neighbor(&self, previous_rows: &[Row], rows: &[Row]) -> Option<usize> {
        let old_index = index_of(previous_rows, &self.identity, self.position.index)?;
        let mut indexes = BTreeMap::new();
        for (index, row) in rows.iter().enumerate() {
            indexes.entry(&row.identity).or_insert(index);
        }
        let mut successors = previous_rows[old_index + 1..].iter();
        let mut predecessors = previous_rows[..old_index].iter().rev();
        let distance = successors.len().max(predecessors.len());
        for _ in 0..distance {
            for row in [successors.next(), predecessors.next()]
                .into_iter()
                .flatten()
            {
                if let Some(index) = indexes.get(&row.identity) {
                    return Some(*index);
                }
            }
        }
        None
    }
}

fn index_of(rows: &[Row], identity: &RowIdentity, hint: usize) -> Option<usize> {
    if rows.get(hint).is_some_and(|row| &row.identity == identity) {
        Some(hint)
    } else {
        rows.iter().position(|row| &row.identity == identity)
    }
}

/// The active-message reveal scrolls only when its resolved row is not
/// completely visible. Partial rows do not count as fully visible.
pub fn reveal_target(
    rows: &[Row],
    identity: &RowIdentity,
    completely_visible: Option<RangeInclusive<usize>>,
) -> Option<usize> {
    let index = rows.iter().position(|row| &row.identity == identity)?;
    (!completely_visible.is_some_and(|range| range.contains(&index))).then_some(index)
}
