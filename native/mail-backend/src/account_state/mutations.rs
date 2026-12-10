//! Account settings mutations. The account owner serializes publication and
//! storage; this module compares revisions and rebases admitted patches only.

use alloc::{collections::VecDeque, string::String, sync::Arc};

use super::{
    folders::{Assignment, Choice, Field, Selection},
    model::{LegacyAccount, QuoteStyle, ShowPictures, SpecialFolderSelection},
    notifications,
};
use crate::folder_roles::Role;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum OverviewValue {
    ShowPictures(ShowPictures),
    RemoteSearchLimit(i32),
}

impl OverviewValue {
    fn index(self) -> usize {
        match self {
            Self::ShowPictures(_) => 0,
            Self::RemoteSearchLimit(_) => 1,
        }
    }

    fn offered(self) -> bool {
        match self {
            Self::ShowPictures(_) => true,
            Self::RemoteSearchLimit(limit) => matches!(limit, 0 | 10 | 25 | 50 | 100 | 250 | 500 | 1000),
        }
    }
}

#[derive(Clone)]
pub struct OverviewRevision {
    value: OverviewValue,
    marker: Arc<()>,
}

impl OverviewRevision {
    fn new(value: OverviewValue) -> Self {
        Self { value, marker: Arc::new(()) }
    }

    pub fn value(&self) -> OverviewValue {
        self.value
    }
}

#[derive(Clone)]
pub struct OverviewEdit {
    displayed: OverviewRevision,
    replacement: OverviewValue,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum OverviewCommit {
    Stale,
    Unchanged,
    Write,
}

/// One account incarnation. Call `clear` on removal and before publishing a
/// replacement even when its ID and values look identical.
#[derive(Default)]
pub struct OverviewRevisions {
    account_id: Option<String>,
    current: Option<[OverviewRevision; 2]>,
}

impl OverviewRevisions {
    pub fn clear(&mut self) {
        self.account_id = None;
        self.current = None;
    }

    pub fn observe(&mut self, account: &LegacyAccount) {
        if self.account_id.as_deref() != Some(account.id.as_str()) {
            self.clear();
            self.account_id = Some(account.id.clone());
        }
        let values = [
            OverviewValue::ShowPictures(account.show_pictures),
            OverviewValue::RemoteSearchLimit(account.remote_search_num_results),
        ];
        if let Some(current) = &mut self.current {
            for (revision, value) in current.iter_mut().zip(values) {
                if revision.value != value {
                    *revision = OverviewRevision::new(value);
                }
            }
        } else {
            self.current = Some(values.map(OverviewRevision::new));
        }
    }

    pub fn revisions(&self) -> Option<&[OverviewRevision; 2]> {
        self.current.as_ref()
    }

    fn matches(&self, revision: &OverviewRevision) -> bool {
        self.current.as_ref().is_some_and(|current| {
            Arc::ptr_eq(&current[revision.value.index()].marker, &revision.marker)
        })
    }

    /// Admit only a changed, offered value on the exact displayed field.
    /// The route checks visibility and excludes another attempt for that field.
    pub fn stage(&self, displayed: &OverviewRevision, replacement: OverviewValue) -> Option<OverviewEdit> {
        (replacement.index() == displayed.value.index()
            && replacement != displayed.value
            && replacement.offered()
            && self.matches(displayed))
            .then(|| OverviewEdit { displayed: displayed.clone(), replacement })
    }

    /// The owner calls this under its account lock before reading storage.
    pub fn still_current(&self, edit: &OverviewEdit) -> bool {
        self.matches(&edit.displayed)
    }

    /// Check twice under the account lock: before reading storage, then again
    /// after publishing any authoritative change observed in that storage read.
    /// The caller passes a scratch copy for a single-field write and publishes
    /// it via `observe` only after persistence succeeds.
    pub fn prepare(
        &mut self,
        edit: &OverviewEdit,
        latest: Option<&mut LegacyAccount>,
    ) -> OverviewCommit {
        if !self.matches(&edit.displayed) {
            return OverviewCommit::Stale;
        }
        let Some(latest) = latest else {
            self.clear();
            return OverviewCommit::Stale;
        };
        self.observe(latest);
        if !self.matches(&edit.displayed) {
            return OverviewCommit::Stale;
        }
        match edit.replacement {
            OverviewValue::ShowPictures(value) if latest.show_pictures != value => latest.show_pictures = value,
            OverviewValue::RemoteSearchLimit(value) if latest.remote_search_num_results != value =>
            {
                latest.remote_search_num_results = value;
            }
            _ => return OverviewCommit::Unchanged,
        }
        OverviewCommit::Write
    }
}

/// An independent field patch, not an account snapshot. Folder selections
/// carry their own freshness/assignment guard into the write transaction.
pub enum Edit {
    Name(String),
    QuoteStyle(QuoteStyle),
    SubscribedFoldersOnly(bool),
    SendClientInfo(bool),
    HideUserAgent(bool),
    HideTimeZone(bool),
    Notification(notifications::PendingEdit),
    Crypto(super::openpgp::CryptoEdit),
}

impl Edit {
    fn apply(&self, account: &mut LegacyAccount) -> FollowUps {
        let mut effects = FollowUps::default();
        match self {
            Self::Name(value) => {
                account.name = Some(value.clone());
                account.profile.name.clone_from(value);
            }
            Self::QuoteStyle(value) => account.quote_style = *value,
            Self::SubscribedFoldersOnly(value) => {
                effects.refresh_folder_list = true;
                account.is_subscribed_folders_only = *value;
            }
            Self::SendClientInfo(value) if account.incoming_server_settings.protocol == "imap" => {
                account.is_send_client_info_enabled = *value;
                account.incoming_server_settings.send_client_info = Some(Some(
                    (if *value { "true" } else { "false" }).into(),
                ));
            }
            Self::SendClientInfo(_) => {}
            Self::HideUserAgent(value) => account.is_hide_user_agent = *value,
            Self::HideTimeZone(value) => account.is_hide_time_zone = *value,
            Self::Notification(edit) => {
                edit.apply(notifications::Fields {
                    settings: &mut account.notification_settings,
                    color: &mut account.profile.color,
                    notify_new_mail: &mut account.is_notify_new_mail,
                    notify_self_new_mail: &mut account.is_notify_self_new_mail,
                    channel_version: account.messages_notification_channel_version,
                });
                effects.recreate_notification_channel =
                    !notifications::PendingEdit::after_save_for_batch(core::slice::from_ref(edit)).is_empty();
            }
            Self::Crypto(edit) => {
                edit.clone().apply(account);
            }
        }
        effects
    }
}

/// If channel recreation is requested, restore notifications only after it
/// succeeds. Folder refresh is separate. Polling owns its own reconciliation.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct FollowUps {
    pub recreate_notification_channel: bool,
    pub refresh_folder_list: bool,
}

enum Patch {
    Edit(Edit),
    Folder(Selection<String>),
}

/// A replayable per-account journal, with one admitted save at a time. Enqueues
/// during a save remain pending; failure retains the entire attempted prefix.
pub struct MutationJournal {
    account_id: String,
    queue: VecDeque<Patch>,
    active: Option<(Arc<()>, usize)>,
}

pub struct Batch {
    marker: Arc<()>,
    candidate: LegacyAccount,
    effects: FollowUps,
}

impl Batch {
    pub fn candidate(&self) -> &LegacyAccount {
        &self.candidate
    }
}

impl MutationJournal {
    pub fn new(account_id: String) -> Self {
        Self { account_id, queue: VecDeque::new(), active: None }
    }

    /// Subscription changes admit a folder-refresh effect with the actual
    /// gesture, not from a later comparison against a concurrently edited row.
    pub fn push(&mut self, displayed: &LegacyAccount, edit: Edit) -> bool {
        if displayed.id != self.account_id
            || matches!(&edit, Edit::SubscribedFoldersOnly(value)
                if *value == displayed.is_subscribed_folders_only)
        {
            return false;
        }
        self.queue.push_back(Patch::Edit(edit));
        true
    }

    pub fn push_folder(&mut self, selection: Selection<String>) -> bool {
        if selection.query.account != self.account_id {
            return false;
        }
        self.queue.push_back(Patch::Folder(selection));
        true
    }

    /// While a write is pending/in-flight, an OS channel read may not replace
    /// the displayed app edits. After a receipt, the host tracks application.
    pub fn channel_change_pending(&self) -> bool {
        self.queue.iter().any(|patch| match patch {
            Patch::Edit(Edit::Notification(edit)) =>
                !notifications::PendingEdit::after_save_for_batch(core::slice::from_ref(edit)).is_empty(),
            _ => false,
        })
    }

    fn rebase(&self, latest: &LegacyAccount) -> (LegacyAccount, FollowUps) {
        let mut candidate = latest.clone();
        let mut effects = FollowUps::default();
        for patch in &self.queue {
            match patch {
                Patch::Edit(edit) => {
                    let next = edit.apply(&mut candidate);
                    effects.refresh_folder_list |= next.refresh_folder_list;
                    effects.recreate_notification_channel |= next.recreate_notification_channel;
                }
                Patch::Folder(selection) => apply_folder(&mut candidate, selection),
            }
        }
        (candidate, effects)
    }

    /// Rebind for display without acknowledging or writing any pending patches.
    pub fn display(&self, latest: &LegacyAccount) -> Option<LegacyAccount> {
        (latest.id == self.account_id).then(|| self.rebase(latest).0)
    }

    /// The owner obtains `latest` and writes the returned candidate under the
    /// same account transaction. Even if the initiating view closes, the owner
    /// completes or reports failure for the admitted batch.
    pub fn prepare(&mut self, latest: &LegacyAccount) -> Option<Batch> {
        if latest.id != self.account_id || self.active.is_some() || self.queue.is_empty() {
            return None;
        }
        let (candidate, effects) = self.rebase(latest);
        let marker = Arc::new(());
        self.active = Some((marker.clone(), self.queue.len()));
        Some(Batch { marker, candidate, effects })
    }

    /// Effects are released exactly once for a successful prefix. A failed
    /// transaction produces no receipt and leaves all patches for a retry.
    pub fn complete(&mut self, batch: Batch, saved: bool) -> Option<FollowUps> {
        let (active, count) = self.active.as_ref()?;
        if !Arc::ptr_eq(active, &batch.marker) {
            return None;
        }
        let count = *count;
        self.active = None;
        if !saved {
            return None;
        }
        drop(self.queue.drain(..count));
        Some(batch.effects)
    }
}

fn apply_folder(account: &mut LegacyAccount, change: &Selection<String>) {
    let (id, imported, mode) = match change.field {
        Field::Initial => (&mut account.auto_expand_folder_id, &mut account.imported_auto_expand_folder, None),
        Field::Special(Role::Archive) => (&mut account.archive_folder_id, &mut account.imported_archive_folder, Some(&mut account.archive_folder_selection)),
        Field::Special(Role::Drafts) => (&mut account.drafts_folder_id, &mut account.imported_drafts_folder, Some(&mut account.drafts_folder_selection)),
        Field::Special(Role::Sent) => (&mut account.sent_folder_id, &mut account.imported_sent_folder, Some(&mut account.sent_folder_selection)),
        Field::Special(Role::Spam) => (&mut account.spam_folder_id, &mut account.imported_spam_folder, Some(&mut account.spam_folder_selection)),
        Field::Special(Role::Trash) => (&mut account.trash_folder_id, &mut account.imported_trash_folder, Some(&mut account.trash_folder_selection)),
        _ => return,
    };
    let choice = match mode.as_deref() {
        Some(SpecialFolderSelection::Automatic) => Choice::Automatic(*id),
        _ => Choice::Manual(*id),
    };
    let current = Assignment { choice, imported_server_id: imported.clone() };
    if let Some(replacement) =
        change.replacement_for(&account.id, account.last_folder_list_refresh_time, &current)
    {
        let (replacement_id, replacement_mode) = match replacement.choice {
            Choice::Manual(id) => (id, SpecialFolderSelection::Manual),
            Choice::Automatic(id) => (id, SpecialFolderSelection::Automatic),
        };
        *id = replacement_id;
        *imported = replacement.imported_server_id;
        if let Some(mode) = mode {
            *mode = replacement_mode;
        }
    }
}
