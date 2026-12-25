//! Inbox-side reader reference, sort pins, and keyboard return. Android owns layout.

use alloc::{collections::VecDeque, string::String};
use core::ops::RangeInclusive;

use crate::inbox_sort::SortField;

use super::identity::{Row, RowIdentity};

const OVERRIDE_LIMIT: usize = 3;

/// Only pin sorts that can move the reader's row as a side effect of reading.
/// A revisit refreshes recency without replacing the original flags.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum PinChange { Keep, Promote, EvictThenPromote }

pub fn pin_change(field: SortField, size: usize, known: bool) -> PinChange {
    if !matches!(field, SortField::Unread | SortField::Starred) {
        PinChange::Keep
    } else if !known && size >= OVERRIDE_LIMIT {
        PinChange::EvictThenPromote
    } else {
        PinChange::Promote
    }
}

/// Exact reader-visible identity, distinct from the proof for mailbox mutations.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MessageReference {
    pub account: String,
    pub folder: i64,
    pub uid: String,
}

impl From<&RowIdentity> for MessageReference {
    fn from(identity: &RowIdentity) -> Self {
        Self {
            account: identity.account.clone(),
            folder: identity.folder,
            uid: identity.uid.clone(),
        }
    }
}

impl MessageReference {
    pub fn matches(&self, row: &Row) -> bool {
        self.account == row.identity.account
            && self.folder == row.identity.folder
            && self.uid == row.identity.uid
    }

    pub fn position(&self, rows: &[Row]) -> Option<usize> {
        rows.iter().position(|row| self.matches(row))
    }
}

/// Two independent, newest-first chains for pager references and adapter IDs.
/// Consume a pair of platform hashes per page in place, replacing them with
/// one-based next links. Equal hashes are never treated as equal identities.
pub fn page_index(words: &mut [i32]) -> bool {
    if words.len() % 4 != 0 || words.len() > i32::MAX as usize { return false; }
    let count = words.len() / 4;
    let (links, heads) = words.split_at_mut(count * 2);
    heads.fill(0);
    for (row, hashes) in links.chunks_exact_mut(2).enumerate() {
        for (column, slot) in hashes.iter_mut().enumerate() {
            let hash = *slot as u32;
            let bucket = ((hash ^ (hash >> 16)) & 0x7fff_ffff) as usize % count;
            *slot = core::mem::replace(&mut heads[bucket * 2 + column], (row + 1) as i32);
        }
    }
    true
}

#[cfg(test)]
#[test]
fn page_index_keeps_every_collision_and_starts_fresh() {
    let mut words = [0, 1, 0, 2, 0, 1, -1, -1, -1, -1, -1, -1];
    assert!(page_index(&mut words));
    assert_eq!(words, [0, 0, 1, 0, 2, 1, 3, 0, 0, 3, 0, 2]);
    assert!(page_index(&mut []));
    assert!(!page_index(&mut [0, 0, 0]));
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct SortOverride {
    pub read: bool,
    pub starred: bool,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct ActiveChange {
    pub previous_position: Option<usize>,
    pub current_position: Option<usize>,
}

#[derive(Default)]
pub struct ReaderState {
    active: Option<MessageReference>,
    sort_overrides: VecDeque<(MessageReference, SortOverride)>,
    keyboard_origin: Option<MessageReference>,
}

impl ReaderState {
    pub fn active(&self) -> Option<&MessageReference> {
        self.active.as_ref()
    }

    pub fn is_active(&self, row: &Row) -> bool {
        self.active().is_some_and(|reference| reference.matches(row))
    }

    pub fn active_position(&self, rows: &[Row]) -> Option<usize> {
        self.active()?.position(rows)
    }

    /// Report only the rows that need redrawing. A reference can remain active even
    /// when no committed row currently matches it (e.g. a filtered query is pending).
    pub fn set_active(
        &mut self,
        reference: Option<MessageReference>,
        rows: &[Row],
        sort: SortField,
    ) -> ActiveChange {
        if self.active == reference && reference.is_some() && pin_change(sort, 0, false) == PinChange::Keep {
            return ActiveChange::default();
        }
        let current_position = reference.as_ref().and_then(|key| key.position(rows));
        if let Some(reference) = &reference {
            if let Some(index) = current_position {
                let pins = &mut self.sort_overrides;
                let previous = pins.iter().position(|(key, _)| key == reference);
                let action = pin_change(sort, pins.len(), previous.is_some());
                if action != PinChange::Keep {
                    if action == PinChange::EvictThenPromote { pins.pop_front(); }
                    let entry = previous.and_then(|i| pins.remove(i)).unwrap_or_else(|| {
                        let row = &rows[index];
                        (reference.clone(), SortOverride { read: row.read, starred: row.starred })
                    });
                    pins.push_back(entry);
                }
            }
        } else {
            self.sort_overrides.clear();
        }

        if self.active == reference {
            return ActiveChange::default();
        }
        let previous_position = self.active_position(rows);
        self.active = reference;
        ActiveChange {
            previous_position,
            current_position,
        }
    }

    /// Original flag values, oldest first. Read/Starred sorting uses these rather
    /// than the changing live flags while the user pages through the reader.
    pub fn sort_overrides(&self) -> impl Iterator<Item = (&MessageReference, SortOverride)> {
        self.sort_overrides.iter().map(|(reference, flags)| (reference, *flags))
    }

    pub fn reveal_target(
        &self,
        rows: &[Row],
        completely_visible: Option<RangeInclusive<usize>>,
    ) -> Option<usize> {
        let index = self.active_position(rows)?;
        (!completely_visible.is_some_and(|range| range.contains(&index))).then_some(index)
    }

    pub fn remember_keyboard_origin(&mut self, in_touch_mode: bool) {
        self.keyboard_origin = if in_touch_mode {
            None
        } else {
            self.active.clone()
        };
    }

    /// The host consumes this once on keyboard return. Use `position` for any
    /// initial reveal and resolve it again against the current rows after layout
    /// (within the same visit and while the list is active, visible and not in touch mode).
    pub fn take_keyboard_origin(&mut self) -> Option<MessageReference> {
        self.keyboard_origin.take()
    }
}
