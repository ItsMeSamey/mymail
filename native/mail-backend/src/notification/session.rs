//! Application-owned account notification sessions. Hosts resolve account and
//! message data before dispatch and execute returned effects in order. A missing
//! session requires restore, including an explicit empty snapshot; it never
//! silently discards persisted notifications.
use alloc::collections::BTreeMap;
use alloc::string::String;
use alloc::vec::Vec;

use super::grouping::{notification_eligibility, Eligibility, NotificationCandidate};
use super::selection::{ActiveRow, OverflowRow, RowKey, SelectionError};
use super::state::{NotificationEffects, NotificationState, PostProjection};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SessionError {
    RestoreRequired,
    InvalidRows(SelectionError),
}

#[derive(Debug)]
pub enum Arrival {
    Rejected(Eligibility),
    Updated(Option<NotificationEffects>),
}

/// Presence, rather than row count, records whether restore has completed.
#[derive(Debug)]
pub struct NotificationSessions<C> {
    accounts: BTreeMap<String, NotificationState<C>>,
}

impl<C> Default for NotificationSessions<C> {
    fn default() -> Self {
        Self { accounts: BTreeMap::new() }
    }
}

impl<C> NotificationSessions<C> {
    /// After a partial durable failure, stop delivery and retire the cache.
    /// Reload authoritative rows before retrying; never blindly replay an
    /// uncertain side effect. This does not clear persisted rows or flags.
    pub fn invalidate_after_failure(&mut self, account_id: &str) {
        self.accounts.remove(account_id);
    }

    pub fn account(&self, account_id: &str) -> Option<&NotificationState<C>> {
        self.accounts.get(account_id)
    }

    /// First restore wins: retries cannot overwrite changes made since restore.
    /// The host must supply only rows whose messages still exist.
    pub fn restore(
        &mut self,
        account_id: String,
        active: Vec<(ActiveRow, C)>,
        overflow: Vec<(OverflowRow, C)>,
    ) -> Result<Option<PostProjection>, SessionError> {
        if self.accounts.contains_key(&account_id) {
            return Ok(None);
        }
        let state = NotificationState::from_rows(active, overflow)
            .map_err(SessionError::InvalidRows)?;
        let post = state.restore();
        self.accounts.insert(account_id, state);
        Ok(post)
    }

    pub fn arrive(
        &mut self,
        account_id: &str,
        candidate: NotificationCandidate,
        sender_matches_identity: bool,
        key: RowKey,
        content: C,
        timestamp: i64,
        free_notification_id: Option<i32>,
        silent: bool,
    ) -> Result<Arrival, SessionError> {
        let eligibility = notification_eligibility(candidate)
            .resolve_sender_identity(sender_matches_identity);
        if eligibility != Eligibility::Eligible {
            return Ok(Arrival::Rejected(eligibility));
        }
        let state = self.accounts.get_mut(account_id).ok_or(SessionError::RestoreRequired)?;
        state.add(key, content, timestamp, free_notification_id, silent)
            .map(Arrival::Updated).map_err(SessionError::InvalidRows)
    }

    /// Read, explicit dismiss and folder/message selectors share removal, but
    /// preserve the caller's distinct new-message-state clearing semantics.
    pub fn remove(
        &mut self,
        account_id: &str,
        keys: &[RowKey],
        clear_new_message_state: bool,
        summary_id: impl FnOnce() -> i32,
    ) -> Result<Option<NotificationEffects>, SessionError> {
        let state = self.accounts.get_mut(account_id).ok_or(SessionError::RestoreRequired)?;
        Ok(state.remove(keys, clear_new_message_state, summary_id))
    }

    /// Clear retires initialization, matching the legacy cache. Its durable
    /// clear and cancellation effects are emitted even for an unloaded account.
    pub fn clear(
        &mut self,
        account_id: &str,
        registered_new_mail_ids: Vec<i32>,
        clear_new_message_state: bool,
    ) -> NotificationEffects {
        self.accounts.remove(account_id).unwrap_or_default()
            .clear(registered_new_mail_ids, clear_new_message_state)
    }
}
