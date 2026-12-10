//! Inbox-side reader reference, sort pins, and keyboard return. Android owns layout.

use alloc::{collections::VecDeque, string::String};
use core::ops::RangeInclusive;

use crate::inbox_sort::SortField;

use super::identity::{Row, RowIdentity};

const OVERRIDE_LIMIT: usize = 3;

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
        if let Some(reference) = &reference {
            if matches!(sort, SortField::Unread | SortField::Starred) {
                if let Some(row) = reference.position(rows).map(|index| &rows[index]) {
                    let previous = self.sort_overrides.iter().position(|(key, _)| key == reference);
                    if let Some(entry) = previous.and_then(|index| self.sort_overrides.remove(index)) {
                        self.sort_overrides.push_back(entry);
                    } else {
                        if self.sort_overrides.len() == OVERRIDE_LIMIT {
                            self.sort_overrides.pop_front();
                        }
                        self.sort_overrides.push_back((
                            reference.clone(),
                            SortOverride {
                                read: row.read,
                                starred: row.starred,
                            },
                        ));
                    }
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
            current_position: self.active_position(rows),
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
