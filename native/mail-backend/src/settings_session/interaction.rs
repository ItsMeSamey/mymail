//! Interaction read model and atomic edits. Persistence remains with the settings owner.
//! Keys/defaults mirror core/preference/interaction; UI aliases mirror GeneralSettingsDataStore.
use alloc::{string::String, vec, vec::Vec};
use alloc::collections::BTreeSet;
use super::{Store, Value};

#[derive(Clone, Copy, Debug, Eq, PartialEq, Ord, PartialOrd)]
pub enum Confirmation { Delete, DeleteStarred, DeleteFromNotification, Spam, Discard, MarkAllRead }
impl Confirmation {
    pub const ALL: [Self; 6] = [Self::Delete, Self::DeleteStarred, Self::DeleteFromNotification, Self::Spam, Self::Discard, Self::MarkAllRead];
    pub const fn ui_value(self) -> &'static str { match self {
        Self::Delete => "delete", Self::DeleteStarred => "delete_starred", Self::DeleteFromNotification => "delete_notif",
        Self::Spam => "spam", Self::Discard => "discard", Self::MarkAllRead => "mark_all_read",
    }}
    pub const fn storage_key(self) -> &'static str { match self {
        Self::Delete => "confirmDelete", Self::DeleteStarred => "confirmDeleteStarred", Self::DeleteFromNotification => "confirmDeleteFromNotification",
        Self::Spam => "confirmSpam", Self::Discard => "confirmDiscardMessage", Self::MarkAllRead => "confirmMarkAllRead",
    }}
    pub const fn default_enabled(self) -> bool { matches!(self, Self::DeleteFromNotification | Self::Discard | Self::MarkAllRead) }
    pub fn from_ui(value: &str) -> Option<Self> { Self::ALL.into_iter().find(|item| item.ui_value() == value) }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PostRemoveNavigation { ReturnToMessageList, ShowPreviousMessage, ShowNextMessage }
impl PostRemoveNavigation {
    pub const ALL: [Self; 3] = [Self::ReturnToMessageList, Self::ShowPreviousMessage, Self::ShowNextMessage];
    pub const fn wire(self) -> &'static str { match self { Self::ReturnToMessageList => "ReturnToMessageList", Self::ShowPreviousMessage => "ShowPreviousMessage", Self::ShowNextMessage => "ShowNextMessage" } }
    pub fn parse(value: &str) -> Option<Self> { Self::ALL.into_iter().find(|item| item.wire() == value) }
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PostMarkUnreadNavigation { StayOnCurrentMessage, ReturnToMessageList }
impl PostMarkUnreadNavigation {
    pub const ALL: [Self; 2] = [Self::StayOnCurrentMessage, Self::ReturnToMessageList];
    pub const fn wire(self) -> &'static str { match self { Self::StayOnCurrentMessage => "StayOnCurrentMessage", Self::ReturnToMessageList => "ReturnToMessageList" } }
    pub fn parse(value: &str) -> Option<Self> { Self::ALL.into_iter().find(|item| item.wire() == value) }
}
pub const POST_REMOVE_KEY: &str = "messageViewPostDeleteAction";
pub const POST_MARK_UNREAD_KEY: &str = "messageViewPostMarkAsReadAction";

#[derive(Clone, Debug, Eq, PartialEq)]
pub struct InteractionSettings {
    /// Kept as a string because the compatible manager preserves unknown imported values.
    pub post_remove: String,
    pub post_mark_unread: PostMarkUnreadNavigation,
    pub confirmations: BTreeSet<Confirmation>,
}
impl InteractionSettings {
    pub fn read(store: &Store) -> Self {
        let post_remove = match store.get(POST_REMOVE_KEY) { Some(Value::Text(value)) => value.clone(), _ => PostRemoveNavigation::ReturnToMessageList.wire().into() };
        let post_mark_unread = match store.get(POST_MARK_UNREAD_KEY) { Some(Value::Text(value)) => PostMarkUnreadNavigation::parse(value), _ => None }.unwrap_or(PostMarkUnreadNavigation::ReturnToMessageList);
        let confirmations = Confirmation::ALL.into_iter().filter(|item| match store.get(item.storage_key()) { Some(Value::Bool(value)) => *value, _ => item.default_enabled() }).collect();
        Self { post_remove, post_mark_unread, confirmations }
    }
    /// Product policy is fixed even when an old backup stored true.
    pub const fn use_volume_keys_for_navigation(&self) -> bool { false }
    pub fn choice_value(&self, ui_key: &str) -> Option<&str> {
        match ui_key { "post_remove_navigation" => Some(&self.post_remove), "post_mark_as_unread_navigation" => Some(self.post_mark_unread.wire()), _ => None }
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum Change {
    Confirmations(BTreeSet<Confirmation>),
    PostRemove(PostRemoveNavigation),
    PostMarkUnread(PostMarkUnreadNavigation),
}
impl Change {
    pub fn choice(ui_key: &str, value: &str) -> Option<Self> {
        match ui_key { "post_remove_navigation" => PostRemoveNavigation::parse(value).map(Self::PostRemove), "post_mark_as_unread_navigation" => PostMarkUnreadNavigation::parse(value).map(Self::PostMarkUnread), _ => None }
    }
    /// All six confirmation keys must be persisted in the same transaction.
    pub fn writes(&self) -> Vec<(&'static str, Value)> {
        match self {
            Self::Confirmations(selected) => Confirmation::ALL.into_iter().map(|item| (item.storage_key(), Value::Bool(selected.contains(&item)))).collect(),
            Self::PostRemove(value) => vec![(POST_REMOVE_KEY, Value::Text(value.wire().into()))],
            Self::PostMarkUnread(value) => vec![(POST_MARK_UNREAD_KEY, Value::Text(value.wire().into()))],
        }
    }
}
