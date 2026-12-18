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

/// A process-wide Android recipe catalog. All rows are projections of the
/// portable plans; callers still supply the actual folder/reference/account
/// and sample the clock after constructing the platform Intent.
pub fn android_catalog() -> alloc::string::String {
    use core::fmt::Write;
    let plans = [
        message(MessageAction::View { folder_id: 0, inbox_folder_id: None }),
        message(MessageAction::View { folder_id: 0, inbox_folder_id: Some(0) }),
        folder(0),
        batch(BatchAction::View { folder_ids: &[0], inbox_folder_id: Some(0) }, 0),
        batch(BatchAction::View { folder_ids: &[0, 1], inbox_folder_id: None }, 0),
        message(MessageAction::Dismiss), message(MessageAction::Reply),
        message(MessageAction::MarkAsRead),
        message(MessageAction::Delete { confirm: false }), message(MessageAction::Delete { confirm: true }),
        message(MessageAction::Archive), message(MessageAction::Spam), message(MessageAction::Star),
        batch(BatchAction::Dismiss, 0), batch(BatchAction::MarkAsRead, 0),
        batch(BatchAction::Delete { confirm: false }, 0), batch(BatchAction::Delete { confirm: true }, 0),
        batch(BatchAction::Archive, 0),
        server_settings(ServerDirection::Incoming, 0), server_settings(ServerDirection::Outgoing, 0),
    ];
    let mut catalog = alloc::string::String::new();
    for plan in plans {
        let target = match plan.target {
            Target::Activity(activity) => match activity {
                ActivityTarget::Message { open_in_unified_inbox } => u8::from(open_in_unified_inbox),
                ActivityTarget::Folder { .. } => 2,
                ActivityTarget::UnifiedInbox => 3,
                ActivityTarget::NewMessages => 4,
                ActivityTarget::Reply => 5,
                ActivityTarget::ConfirmDelete => 6,
                ActivityTarget::EditServerSettings(ServerDirection::Incoming) => 7,
                ActivityTarget::EditServerSettings(ServerDirection::Outgoing) => 8,
            },
            Target::Service(service) => match service {
                ServiceTarget::Dismiss => 9,
                ServiceTarget::MarkAsRead => 10,
                ServiceTarget::Delete => 11,
                ServiceTarget::Archive => 12,
                ServiceTarget::Spam => 13,
                ServiceTarget::Star => 14,
            },
        };
        let flags = u8::from(matches!(plan.target, Target::Service(_)))
            | ((plan.replacement == Replacement::CancelCurrent) as u8) << 1
            | ((matches!(plan.identity, Identity::DeleteAllConfirmation { .. })) as u8) << 2;
        let prefix = match plan.identity {
            Identity::Message(key) => match key {
                MessageKey::MessageView => "messageView", MessageKey::Dismiss => "dismiss",
                MessageKey::Reply => "reply", MessageKey::MarkAsRead => "markAsRead",
                MessageKey::Delete => "delete", MessageKey::DeleteConfirmation => "deleteConfirmation",
                MessageKey::Archive => "archive", MessageKey::Spam => "spam", MessageKey::Star => "star",
            },
            Identity::MessageList { .. } => "messageList",
            Identity::Account(AccountKey::UnifiedInbox) => "unifiedInbox",
            Identity::Account(AccountKey::NewMessages) => "newMessages",
            Identity::Batch { key, .. } => match key {
                BatchKey::DismissAll => "dismissAll", BatchKey::MarkAllAsRead => "markAllAsRead",
                BatchKey::DeleteAll => "deleteAll", BatchKey::ArchiveAll => "archiveAll",
            },
            Identity::DeleteAllConfirmation { .. } => "deleteAllConfirmation",
            Identity::ServerSettings(_) => "",
        };
        writeln!(catalog, "{target}:{flags}:{prefix}").expect("String writer");
    }
    catalog
}

#[cfg(test)]
mod android_tests {
    #[test]
    fn android_pending_intent_recipe_slots_are_stable() {
        assert_eq!(super::android_catalog(), concat!(
            "0:0:messageView\n1:0:messageView\n2:0:messageList\n3:0:unifiedInbox\n4:0:newMessages\n",
            "9:1:dismiss\n5:0:reply\n10:1:markAsRead\n11:1:delete\n6:0:deleteConfirmation\n",
            "12:1:archive\n13:1:spam\n14:1:star\n9:1:dismissAll\n10:1:markAllAsRead\n",
            "11:1:deleteAll\n6:6:deleteAllConfirmation\n12:1:archiveAll\n7:0:\n8:0:\n",
        ));
    }
}
