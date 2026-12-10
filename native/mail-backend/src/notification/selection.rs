//! New-mail notification row selection for one account.
//!
//! The adapter supplies opaque, snapshot-local message keys and platform slot
//! IDs. Account lookup, holder content, notification ID allocation, persistence,
//! and publishing remain outside policy.
use alloc::collections::BTreeSet;
use alloc::vec::Vec;

pub const MAX_ACTIVE_ROWS: usize = 9;

pub type RowKey = u64;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ActiveRow {
    pub key: RowKey,
    pub timestamp: i64,
    pub notification_id: i32,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct OverflowRow {
    pub key: RowKey,
    pub timestamp: i64,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SelectionError {
    TooManyActiveRows,
    DuplicateRowKey,
    DuplicateNotificationId,
    MissingNotificationId,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AddTransition {
    /// Replace the holder's content without changing its timestamp or position.
    ActiveUpdated(ActiveRow),
    /// Replace the holder's content without updating the posted notifications.
    OverflowUpdated,
    /// Post the new active row. A demoted row's slot has been reused.
    Inserted {
        active: ActiveRow,
        demoted: Option<OverflowRow>,
    },
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ActiveRemoval {
    pub removed: ActiveRow,
    pub promoted: Option<ActiveRow>,
}

#[derive(Debug, Default, Eq, PartialEq)]
pub struct RemoveTransition {
    /// These removals precede any active removal or promotion.
    pub removed_overflow: Vec<RowKey>,
    /// Each removal cancels its slot before its optional replacement is posted.
    pub active: Vec<ActiveRemoval>,
}

impl RemoveTransition {
    pub fn is_empty(&self) -> bool {
        self.removed_overflow.is_empty() && self.active.is_empty()
    }
}

#[derive(Debug, Default, Eq, PartialEq)]
pub struct NotificationSelection {
    active: Vec<ActiveRow>,
    overflow: Vec<OverflowRow>,
}

impl NotificationSelection {
    /// Preserve restored row order, which is supplied by the storage adapter.
    pub fn from_rows(
        active: Vec<ActiveRow>,
        overflow: Vec<OverflowRow>,
    ) -> Result<Self, SelectionError> {
        if active.len() > MAX_ACTIVE_ROWS {
            return Err(SelectionError::TooManyActiveRows);
        }
        let mut keys = BTreeSet::new();
        for key in active
            .iter()
            .map(|row| row.key)
            .chain(overflow.iter().map(|row| row.key))
        {
            if !keys.insert(key) {
                return Err(SelectionError::DuplicateRowKey);
            }
        }
        for (index, row) in active.iter().enumerate() {
            if active[..index]
                .iter()
                .any(|other| other.notification_id == row.notification_id)
            {
                return Err(SelectionError::DuplicateNotificationId);
            }
        }
        Ok(Self { active, overflow })
    }

    pub fn active(&self) -> &[ActiveRow] {
        &self.active
    }

    pub fn overflow(&self) -> &[OverflowRow] {
        &self.overflow
    }

    pub fn keys(&self) -> impl Iterator<Item = RowKey> + '_ {
        self.active
            .iter()
            .map(|row| row.key)
            .chain(self.overflow.iter().map(|row| row.key))
    }

    pub fn new_messages_count(&self) -> usize {
        self.active.len() + self.overflow.len()
    }

    pub fn is_empty(&self) -> bool {
        self.active.is_empty()
    }

    pub fn is_single_message_notification(&self) -> bool {
        self.active.len() == 1
    }

    /// Only a new row with a free active slot needs an allocated ID. Returning
    /// `MissingNotificationId` leaves the snapshot untouched for the adapter
    /// to allocate an ID and retry, avoiding allocation for refresh/demotion.
    pub fn add(
        &mut self,
        key: RowKey,
        timestamp: i64,
        free_notification_id: Option<i32>,
    ) -> Result<AddTransition, SelectionError> {
        if let Some(&row) = self.active.iter().find(|row| row.key == key) {
            return Ok(AddTransition::ActiveUpdated(row));
        }
        if self.overflow.iter().any(|row| row.key == key) {
            return Ok(AddTransition::OverflowUpdated);
        }

        let (notification_id, demoted) = if self.active.len() == MAX_ACTIVE_ROWS {
            let last = self.active.pop().expect("nonzero active limit");
            let demoted = OverflowRow {
                key: last.key,
                timestamp: last.timestamp,
            };
            self.overflow.insert(0, demoted);
            (last.notification_id, Some(demoted))
        } else {
            let id = free_notification_id.ok_or(SelectionError::MissingNotificationId)?;
            if self.active.iter().any(|row| row.notification_id == id) {
                return Err(SelectionError::DuplicateNotificationId);
            }
            (id, None)
        };
        let active = ActiveRow {
            key,
            timestamp,
            notification_id,
        };
        self.active.insert(0, active);
        Ok(AddTransition::Inserted { active, demoted })
    }

    /// Remove selected keys in selector order within each group. Drop selected
    /// overflow rows first so they cannot be promoted. Each promotion appends
    /// the first remaining overflow row to the active list and reuses the
    /// removed active row's ID. Unknown and repeated keys are ignored.
    pub fn remove(&mut self, keys: &[RowKey]) -> RemoveTransition {
        let mut result = RemoveTransition::default();
        if self.is_empty() || keys.is_empty() {
            return result;
        }

        if !self.overflow.is_empty() {
            let mut candidates: BTreeSet<RowKey> = keys.iter().copied().collect();
            let mut removed = BTreeSet::new();
            self.overflow.retain(|row| {
                if candidates.remove(&row.key) {
                    removed.insert(row.key);
                    false
                } else {
                    true
                }
            });
            result
                .removed_overflow
                .extend(keys.iter().copied().filter(|key| removed.remove(key)));
        }

        let mut promoted_count = 0;
        for key in keys {
            let Some(index) = self.active.iter().position(|row| row.key == *key) else {
                continue;
            };
            let removed = self.active.remove(index);
            let promoted = self.overflow.get(promoted_count).map(|row| ActiveRow {
                key: row.key,
                timestamp: row.timestamp,
                notification_id: removed.notification_id,
            });
            if let Some(row) = promoted {
                promoted_count += 1;
                self.active.push(row);
            }
            result.active.push(ActiveRemoval { removed, promoted });
        }
        self.overflow.drain(..promoted_count);
        result
    }
}
