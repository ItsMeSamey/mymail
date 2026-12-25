//! Per-account new-mail state and effect planning. Account lookup, serialization
//! of transitions, durable stores, slot allocation and posting are platform
//! responsibilities. The reducer never performs any of those effects itself.
//! If durable changes fail, the account-session owner should invalidate and
//! reload the session before accepting another transition.

use alloc::collections::BTreeMap;
use alloc::vec;
use alloc::vec::Vec;

use super::selection::{
    ActiveRow, AddTransition, NotificationSelection, OverflowRow, RowKey, SelectionError,
};
use super::single::{project_child, SingleNotification};
use super::summary::{create_summary_notification, NotificationCounts, SummaryNotification};

/// Ordered operations for the account's durable notification rows. A slot
/// reuse must demote the old row before adding or promoting the replacement.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StoreEffect {
    Add(ActiveRow),
    /// The holder has already been removed from memory; the store adapter
    /// must identify its durable row using the supplied key.
    Remove(RowKey),
    ChangeToInactive(RowKey),
    ChangeToActive { key: RowKey, notification_id: i32 },
    Clear,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum NewMessageEffect {
    Set { key: RowKey, new_message: bool },
    Clear,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ChildProjection {
    pub row: ActiveRow,
    /// Children are always silent. This legacy flag is not a privacy switch.
    pub add_lock_screen_notification: bool,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SummaryProjection {
    /// Ordered active rows, including all action targets (not only inbox lines).
    pub active: Vec<ActiveRow>,
    pub inactive_count: usize,
    pub timestamp: i64,
    pub silent: bool,
}

/// Resolve and dispatch against the exact post-transition snapshot, before
/// any further mutation. Row keys may remain live after their slots are reused.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PostProjection {
    /// Cancel all listed IDs before posting any child, then post the summary.
    pub cancel_notification_ids: Vec<i32>,
    pub counts: NotificationCounts,
    pub children: Vec<ChildProjection>,
    pub summary: Option<SummaryProjection>,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct NotificationEffects {
    /// Apply the durable row changes, then update new-message flags, then post.
    pub store: Vec<StoreEffect>,
    pub new_message: Vec<NewMessageEffect>,
    pub post: PostProjection,
}

/// Each key owns exactly one holder's content, independent of its current slot.
/// Keys are account-scoped; no message identity or account configuration is
/// inferred from them. Callers supplying snapshot-local keys can use unit
/// content and resolve output keys against their own holder table.
#[derive(Debug)]
pub struct NotificationState<C> {
    selection: NotificationSelection,
    content: BTreeMap<RowKey, C>,
}

impl<C> Default for NotificationState<C> {
    fn default() -> Self {
        Self {
            selection: NotificationSelection::default(),
            content: BTreeMap::new(),
        }
    }
}

impl<C> NotificationState<C> {
    /// Load existing rows without changing new-message flags or rewriting
    /// durable rows. Each list keeps the storage adapter's restored order.
    pub fn from_rows(
        active: Vec<(ActiveRow, C)>,
        overflow: Vec<(OverflowRow, C)>,
    ) -> Result<Self, SelectionError> {
        let (active, active_content): (Vec<_>, Vec<_>) = active.into_iter().unzip();
        let (overflow, overflow_content): (Vec<_>, Vec<_>) = overflow.into_iter().unzip();
        let selection = NotificationSelection::from_rows(active, overflow)?;
        let content = selection
            .keys()
            .zip(active_content.into_iter().chain(overflow_content))
            .collect();
        Ok(Self { selection, content })
    }

    pub fn selection(&self) -> &NotificationSelection {
        &self.selection
    }

    pub fn content(&self, key: RowKey) -> Option<&C> {
        self.content.get(&key)
    }

    /// Resolve the child against the post-transition state and apply the
    /// ordinary child presentation policy without copying its content.
    pub fn present_child<'state, A>(
        &'state self,
        child: ChildProjection,
        actions: impl FnOnce(&'state C) -> A,
    ) -> Option<SingleNotification<'state, C, A>> {
        let content = self.content(child.row.key)?;
        Some(project_child(
            child.row.notification_id,
            child.row.timestamp,
            content,
            actions(content),
            child.add_lock_screen_notification,
        ))
    }

    /// Apply the summary presentation policy against the post-transition
    /// state. The visitor can consume the plan or borrow its holder content,
    /// but cannot retain the temporary ordered row slice. The registry is
    /// consulted only for a single-message summary.
    pub fn with_summary<'state, R>(
        &'state self,
        summary: &SummaryProjection,
        account_number: i32,
        single_summary_id: impl FnOnce() -> i32,
        has_archive_folder: bool,
        confirm_delete: bool,
        visit: impl for<'rows> FnOnce(SummaryNotification<'rows, &'state C>) -> R,
    ) -> Option<R> {
        let rows = summary
            .active
            .iter()
            .map(|row| self.content(row.key).map(|content| (row.timestamp, content)))
            .collect::<Option<Vec<_>>>()?;
        create_summary_notification(
            &rows,
            summary.inactive_count,
            account_number,
            single_summary_id,
            summary.silent,
            has_archive_folder,
            confirm_delete,
        )
        .map(visit)
    }

    /// Repost every active child and the summary silently after initialization.
    /// The account-session owner decides when initialization is required; an
    /// already-loaded account is not automatically reposted by add or remove.
    pub fn restore(&self) -> Option<PostProjection> {
        if self.selection.is_empty() {
            return None;
        }
        Some(self.project(Vec::new(), self.selection.active().iter().copied(), true))
    }

    /// An existing active row refreshes its child and summary at its original
    /// timestamp. An existing overflow row updates only its retained content.
    /// A missing or colliding free ID leaves the state unchanged.
    pub fn add(
        &mut self,
        key: RowKey,
        content: C,
        timestamp: i64,
        free_notification_id: Option<i32>,
        silent: bool,
    ) -> Result<Option<NotificationEffects>, SelectionError> {
        let transition = self.selection.add(key, timestamp, free_notification_id)?;
        self.content.insert(key, content);

        let mut store = Vec::new();
        let mut new_message = Vec::new();
        let mut cancel = Vec::new();
        let active = match transition {
            AddTransition::OverflowUpdated => return Ok(None),
            AddTransition::ActiveUpdated(active) => active,
            AddTransition::Inserted { active, demoted } => {
                if let Some(demoted) = demoted {
                    store.push(StoreEffect::ChangeToInactive(demoted.key));
                    cancel.push(active.notification_id);
                }
                store.push(StoreEffect::Add(active));
                new_message.push(NewMessageEffect::Set {
                    key,
                    new_message: true,
                });
                active
            }
        };
        Ok(Some(NotificationEffects {
            store,
            new_message,
            post: self.project(cancel, core::iter::once(active), silent),
        }))
    }

    /// Remove selected overflow rows first, then cancel affected child slots
    /// and post any promotions. The summary is updated silently, or canceled
    /// when the last active row is gone. An unknown key produces no effects.
    pub fn remove(
        &mut self,
        keys: &[RowKey],
        clear_new_message_state: bool,
        summary_id: impl FnOnce() -> i32,
    ) -> Option<NotificationEffects> {
        let transition = self.selection.remove(keys);
        if transition.is_empty() {
            return None;
        }

        let mut store = Vec::new();
        let mut new_message = Vec::new();
        let mut cancel = Vec::new();
        let mut promoted_rows = Vec::new();
        for key in transition.removed_overflow {
            self.remove_content(key, &mut store, &mut new_message, clear_new_message_state);
        }
        for removal in transition.active {
            self.remove_content(
                removal.removed.key,
                &mut store,
                &mut new_message,
                clear_new_message_state,
            );
            cancel.push(removal.removed.notification_id);
            if let Some(promoted) = removal.promoted {
                store.push(StoreEffect::ChangeToActive {
                    key: promoted.key,
                    notification_id: promoted.notification_id,
                });
                promoted_rows.push(promoted);
            }
        }
        if self.selection.is_empty() {
            cancel.push(summary_id());
        }

        Some(NotificationEffects {
            store,
            new_message,
            post: self.project(cancel, promoted_rows, true),
        })
    }

    /// Clear the durable rows even when the memory cache is already empty.
    /// Cancel all registered new-mail slots, not only the occupied ones;
    /// a removed account may provide these using its last known account number.
    /// The account-session owner must also retire the corresponding entry so
    /// that a later restore reads the authoritative store again.
    pub fn clear(
        &mut self,
        registered_new_mail_ids: Vec<i32>,
        clear_new_message_state: bool,
    ) -> NotificationEffects {
        self.selection = NotificationSelection::default();
        self.content.clear();
        NotificationEffects {
            store: vec![StoreEffect::Clear],
            new_message: if clear_new_message_state {
                vec![NewMessageEffect::Clear]
            } else {
                Vec::new()
            },
            post: self.project(registered_new_mail_ids, core::iter::empty(), true),
        }
    }

    fn remove_content(
        &mut self,
        key: RowKey,
        store: &mut Vec<StoreEffect>,
        new_message: &mut Vec<NewMessageEffect>,
        clear_new_message_state: bool,
    ) {
        self.content.remove(&key);
        store.push(StoreEffect::Remove(key));
        if clear_new_message_state {
            new_message.push(NewMessageEffect::Set {
                key,
                new_message: false,
            });
        }
    }

    fn project(
        &self,
        cancel_notification_ids: Vec<i32>,
        children: impl IntoIterator<Item = ActiveRow>,
        silent: bool,
    ) -> PostProjection {
        let active = self.selection.active();
        let inactive_count = self.selection.overflow().len();
        let add_lock_screen_notification = self.selection.is_single_message_notification();
        PostProjection {
            cancel_notification_ids,
            counts: NotificationCounts {
                active: active.len(),
                inactive: inactive_count,
            },
            children: children
                .into_iter()
                .map(|row| ChildProjection {
                    row,
                    add_lock_screen_notification,
                })
                .collect(),
            summary: active.first().map(|first| SummaryProjection {
                active: active.to_vec(),
                inactive_count,
                timestamp: first.timestamp,
                silent,
            }),
        }
    }
}
