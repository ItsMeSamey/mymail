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
        let hit = self.active.iter().position(|row| row.key == key);
        let kind = arrival(self.active.len(), hit, || self.overflow.iter().any(|row| row.key == key));
        let (notification_id, demoted) = match kind {
            Arrival::Active(index) => return Ok(AddTransition::ActiveUpdated(self.active[index])),
            Arrival::Overflow => return Ok(AddTransition::OverflowUpdated),
            Arrival::Reuse => {
                let last = self.active.pop().expect("nonzero active limit");
                let demoted = OverflowRow {
                    key: last.key,
                    timestamp: last.timestamp,
                };
                self.overflow.insert(0, demoted);
                (last.notification_id, Some(demoted))
            }
            Arrival::Allocate => {
                let id = free_notification_id.ok_or(SelectionError::MissingNotificationId)?;
                if self.active.iter().any(|row| row.notification_id == id) {
                    return Err(SelectionError::DuplicateNotificationId);
                }
                (id, None)
            }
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

        // Only retain keys supplied by the selector, not a second map of
        // every message in the backlog.
        let mut positions: alloc::collections::BTreeMap<_, _> =
            keys.iter().map(|&key| (key, None)).collect();
        for (index, key) in self.keys().enumerate() {
            if let Some(found) = positions.get_mut(&key) { *found = Some(index); }
        }
        let active = self.active.len();
        let mut plan = Removal::new(active, self.new_messages_count());
        for key in keys {
            if let Some(index) = positions.remove(key).flatten() {
                if plan.mark(index) { result.removed_overflow.push(*key); }
            }
        }
        for (index, promotion) in plan.promotions() {
            let removed = self.active[index];
            let promoted = promotion.map(|index| {
                let row = self.overflow[index - active];
                ActiveRow { key: row.key, timestamp: row.timestamp, notification_id: removed.notification_id }
            });
            result.active.push(ActiveRemoval { removed, promoted });
        }
        let mut drop_row = plan.taken.into_iter();
        self.active.retain(|_| !drop_row.next().unwrap());
        self.overflow.retain(|_| !drop_row.next().unwrap());
        self.active.extend(result.active.iter().filter_map(|row| row.promoted));
        result
    }
}

enum Arrival {
    Active(usize),
    Overflow,
    Allocate,
    Reuse,
}

fn arrival(active: usize, hit: Option<usize>, overflow_hit: impl FnOnce() -> bool) -> Arrival {
    if let Some(index) = hit {
        Arrival::Active(index)
    } else if overflow_hit() {
        Arrival::Overflow
    } else if active == MAX_ACTIVE_ROWS {
        Arrival::Reuse
    } else {
        Arrival::Allocate
    }
}

/// Same policy as NotificationSelection::add. Do not reconstruct the backlog
/// or allocate a platform ID for an Android content refresh.
pub fn arrival_slot(active: usize, hit: i32, overflow_hit: bool) -> Option<i32> {
    if active > MAX_ACTIVE_ROWS || hit < -1 || (hit >= 0 && hit as usize >= active) {
        return None;
    }
    Some(match arrival(active, usize::try_from(hit).ok(), || overflow_hit) {
        Arrival::Active(index) => index as i32,
        Arrival::Overflow => -1,
        Arrival::Allocate => -2,
        Arrival::Reuse => -3,
    })
}

/// Positions refer to the original snapshot, never to a partially updated
/// list. Each row is visited at most once when selecting replacements.
struct Removal {
    first_overflow: usize,
    taken: Vec<bool>,
    active: [usize; MAX_ACTIVE_ROWS],
    count: usize,
}

impl Removal {
    fn new(first_overflow: usize, total: usize) -> Self {
        Self {
            first_overflow,
            taken: alloc::vec![false; total],
            active: [0; MAX_ACTIVE_ROWS],
            count: 0,
        }
    }

    /// Return true only for a newly removed overflow row.
    fn mark(&mut self, index: usize) -> bool {
        if core::mem::replace(&mut self.taken[index], true) { return false; }
        if index >= self.first_overflow { return true; }
        self.active[self.count] = index;
        self.count += 1;
        false
    }

    fn promotions(&mut self) -> impl Iterator<Item = (usize, Option<usize>)> + '_ {
        let mut available = self.taken.iter_mut().enumerate().skip(self.first_overflow)
            .filter_map(|(index, taken)| (!core::mem::replace(taken, true)).then_some(index));
        self.active[..self.count].iter().map(move |&index| (index, available.next()))
    }
}

/// Input prefix: selected snapshot indices. Output prefix: two counts,
/// removed overflow indices, (active, promoted or -1) pairs, remaining
/// overflow indices. Even if no replacement exists, each removed active
/// row needs at most two words. Leading active slots are indexed from zero;
/// overflow indices are relative to the beginning of the overflow list.
pub fn removal_slots(active: usize, count: usize, words: &mut [i32]) -> Option<usize> {
    let total = words.len().checked_sub(active.checked_add(2)?)?;
    if active == 0 || active > MAX_ACTIVE_ROWS || active > total || count > total
        || total > i32::MAX as usize { return None; }
    let mut plan = Removal::new(active, total);
    words.copy_within(..count, 2);
    let mut next = 2;
    for i in 2..count + 2 {
        let index = words[i] as usize;
        if index >= total { return None; }
        if plan.mark(index) {
            words[next] = (index - active) as i32;
            next += 1;
        }
    }
    words[0] = (next - 2) as i32;
    words[1] = plan.count as i32;
    for (index, promotion) in plan.promotions() {
        words[next] = index as i32;
        words[next + 1] = promotion.map_or(-1, |p| (p - active) as i32);
        next += 2;
    }
    for (index, &taken) in plan.taken[active..].iter().enumerate() {
        if !taken {
            words[next] = index as i32;
            next += 1;
        }
    }
    Some(next)
}

#[cfg(test)]
mod android_slots {
    use super::*;

    #[test]
    fn refresh_does_not_take_another_platform_slot() {
        assert_eq!(arrival_slot(9, 3, false), Some(3));
        assert_eq!(arrival_slot(9, -1, true), Some(-1));
        assert_eq!(arrival_slot(8, -1, false), Some(-2));
        assert_eq!(arrival_slot(9, -1, false), Some(-3));
        assert_eq!(arrival_slot(8, 8, false), None);
    }

    #[test]
    fn never_promote_a_selected_overflow_row() {
        let mut words = [1, 3, 0, 3, 0, 0, 0, 0, 0, 0]; // two active and four overflow
        let n = removal_slots(2, 4, &mut words).unwrap();
        assert_eq!(&words[..n], &[1, 2, 1, 1, 0, 0, 2, 3]);
        let mut words = [0, 1, 0, 0, 0, 0];
        assert_eq!(removal_slots(2, 2, &mut words), Some(6));
        assert_eq!(words, [0, 2, 0, -1, 1, -1]);
    }
}
