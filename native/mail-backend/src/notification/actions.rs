//! Portable policy behind LegacyMailNotificationActionCreator.
//! The host resolves account/default-folder data, supplies a clock sample, retains the
//! original message references for payloads, and builds immutable pending intents.

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum MessageAction {
    View { folder_id: i64, inbox_folder_id: Option<i64> },
    Dismiss,
    Reply,
    MarkAsRead,
    Delete { confirm: bool },
    Archive,
    Spam,
    Star,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum BatchAction<'a> {
    View { folder_ids: &'a [i64], inbox_folder_id: Option<i64> },
    Dismiss,
    MarkAsRead,
    Delete { confirm: bool },
    Archive,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum ServerDirection {
    Incoming,
    Outgoing,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum ActivityTarget {
    Message { open_in_unified_inbox: bool },
    Folder { folder_id: i64 },
    UnifiedInbox,
    NewMessages,
    Reply,
    ConfirmDelete,
    EditServerSettings(ServerDirection),
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum ServiceTarget {
    Dismiss,
    MarkAsRead,
    Delete,
    Archive,
    Spam,
    Star,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Target {
    Activity(ActivityTarget),
    Service(ServiceTarget),
}

/// Distinct identity namespaces matching the legacy `Intent.data` path prefixes.
/// The original account ID and encoded message identity are owned by the caller.
#[derive(Clone, Copy, PartialEq, Eq)]
pub enum MessageKey {
    MessageView,
    Dismiss,
    Reply,
    MarkAsRead,
    Delete,
    DeleteConfirmation,
    Archive,
    Spam,
    Star,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum AccountKey {
    UnifiedInbox,
    NewMessages,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum BatchKey {
    DismissAll,
    MarkAllAsRead,
    DeleteAll,
    ArchiveAll,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Identity {
    /// Prefix plus the full MessageReference.toIdentityString(), not UID alone.
    Message(MessageKey),
    /// Prefix plus account ID and folder ID.
    MessageList { folder_id: i64 },
    /// Prefix plus account ID.
    Account(AccountKey),
    /// Prefix plus account ID and timestamp, independent of reused notification IDs.
    Batch { key: BatchKey, timestamp_ms: i64 },
    /// Legacy deleteAllConfirmation path includes the timestamp only.
    DeleteAllConfirmation { timestamp_ms: i64 },
    /// Preserve the direction/account-specific feature launcher data URI.
    ServerSettings(ServerDirection),
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Replacement {
    UpdateCurrent,
    CancelCurrent,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub struct ActionPlan {
    pub target: Target,
    pub identity: Identity,
    pub request_code: i32,
    pub replacement: Replacement,
}

impl ActionPlan {
    const fn update(target: Target, identity: Identity) -> Self {
        Self { target, identity, request_code: 0, replacement: Replacement::UpdateCurrent }
    }
}

pub fn message(action: MessageAction) -> ActionPlan {
    let (target, key) = match action {
        MessageAction::View { folder_id, inbox_folder_id } => (
            Target::Activity(ActivityTarget::Message {
                open_in_unified_inbox: inbox_folder_id == Some(folder_id),
            }),
            MessageKey::MessageView,
        ),
        MessageAction::Dismiss => (Target::Service(ServiceTarget::Dismiss), MessageKey::Dismiss),
        MessageAction::Reply => (Target::Activity(ActivityTarget::Reply), MessageKey::Reply),
        MessageAction::MarkAsRead => (Target::Service(ServiceTarget::MarkAsRead), MessageKey::MarkAsRead),
        MessageAction::Delete { confirm: true } => (
            Target::Activity(ActivityTarget::ConfirmDelete),
            MessageKey::DeleteConfirmation,
        ),
        MessageAction::Delete { confirm: false } => (Target::Service(ServiceTarget::Delete), MessageKey::Delete),
        MessageAction::Archive => (Target::Service(ServiceTarget::Archive), MessageKey::Archive),
        MessageAction::Spam => (Target::Service(ServiceTarget::Spam), MessageKey::Spam),
        MessageAction::Star => (Target::Service(ServiceTarget::Star), MessageKey::Star),
    };
    ActionPlan::update(target, Identity::Message(key))
}

/// `folder_id` is either the requested folder or the account's already-resolved default.
pub const fn folder(folder_id: i64) -> ActionPlan {
    ActionPlan::update(
        Target::Activity(ActivityTarget::Folder { folder_id }),
        Identity::MessageList { folder_id },
    )
}

pub fn batch(action: BatchAction<'_>, timestamp_ms: i64) -> ActionPlan {
    let (target, key) = match action {
        BatchAction::View { folder_ids, inbox_folder_id } => {
            // No deduplication needed: testing a common folder is equivalent to
            // the legacy set of distinct folders having length one.
            if inbox_folder_id.is_some_and(|inbox| folder_ids.iter().all(|&id| id == inbox)) {
                return ActionPlan::update(
                    Target::Activity(ActivityTarget::UnifiedInbox),
                    Identity::Account(AccountKey::UnifiedInbox),
                );
            }
            if let Some((&first, rest)) = folder_ids.split_first() {
                if rest.iter().all(|&id| id == first) {
                    return folder(first);
                }
            }
            return ActionPlan::update(
                Target::Activity(ActivityTarget::NewMessages),
                Identity::Account(AccountKey::NewMessages),
            );
        }
        BatchAction::Dismiss => (ServiceTarget::Dismiss, BatchKey::DismissAll),
        BatchAction::MarkAsRead => (ServiceTarget::MarkAsRead, BatchKey::MarkAllAsRead),
        BatchAction::Delete { confirm: true } => {
            return ActionPlan {
                target: Target::Activity(ActivityTarget::ConfirmDelete),
                identity: Identity::DeleteAllConfirmation { timestamp_ms },
                request_code: 0,
                replacement: Replacement::CancelCurrent,
            };
        }
        BatchAction::Delete { confirm: false } => (ServiceTarget::Delete, BatchKey::DeleteAll),
        BatchAction::Archive => (ServiceTarget::Archive, BatchKey::ArchiveAll),
    };
    ActionPlan::update(Target::Service(target), Identity::Batch { key, timestamp_ms })
}

pub const fn server_settings(direction: ServerDirection, account_number: i32) -> ActionPlan {
    ActionPlan {
        request_code: account_number,
        ..ActionPlan::update(
            Target::Activity(ActivityTarget::EditServerSettings(direction)),
            Identity::ServerSettings(direction),
        )
    }
}
