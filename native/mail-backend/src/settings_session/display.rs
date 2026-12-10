//! Display preference projection. Keys/defaults mirror core/preference/display.
//! This module prepares values only; the session owner serializes persistence.
use alloc::borrow::ToOwned;
use super::{Store, Value};

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AppTheme { Light, Dark, FollowSystem }
impl AppTheme {
    pub fn parse(value: &str) -> Option<Self> { match value { "LIGHT" | "light" => Some(Self::Light), "DARK" | "dark" => Some(Self::Dark), "FOLLOW_SYSTEM" | "follow_system" => Some(Self::FollowSystem), _ => None } }
    pub const fn wire(self) -> &'static str { match self { Self::Light => "LIGHT", Self::Dark => "DARK", Self::FollowSystem => "FOLLOW_SYSTEM" } }
    pub const fn dark(self, system_dark: bool) -> bool { match self { Self::Light => false, Self::Dark => true, Self::FollowSystem => system_dark } }
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DateTimeFormat { Contextual, Full, Iso }
impl DateTimeFormat {
    pub fn parse(value: &str) -> Option<Self> { match value { "Contextual" => Some(Self::Contextual), "Full" => Some(Self::Full), "ISO" => Some(Self::Iso), _ => None } }
    pub const fn wire(self) -> &'static str { match self { Self::Contextual => "Contextual", Self::Full => "Full", Self::Iso => "ISO" } }
}
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MessageListSettings {
    pub correspondent_names: bool,
    pub contact_name: bool,
    pub contact_picture: bool,
    pub preview_lines: i32,
    pub date_time_format: DateTimeFormat,
}
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct InboxSettings { pub sender_above_subject: bool, pub threaded_view: bool }
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct VisualSettings { pub auto_fit_width: bool, pub expand_all_folders: bool, pub message_list: MessageListSettings }
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MiscSettings { pub show_recent_changes: bool, pub show_setup_archive_folder_dialog: bool }
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DisplaySettings { pub app_theme: AppTheme, pub inbox: InboxSettings, pub visual: VisualSettings, pub misc: MiscSettings }

fn boolean(store: &Store, key: &str, fallback: bool) -> bool {
    match store.get(key) { Some(Value::Bool(value)) => *value, Some(Value::Text(value)) => value.eq_ignore_ascii_case("true"), _ => fallback }
}
fn integer(store: &Store, key: &str, fallback: i32) -> i32 {
    match store.get(key) { Some(Value::Int(value)) => *value, Some(Value::Text(value)) => value.parse().unwrap_or(fallback), _ => fallback }
}
fn text<'a>(store: &'a Store, key: &str) -> Option<&'a str> { match store.get(key) { Some(Value::Text(value)) => Some(value), _ => None } }
fn string(value: &str) -> Value { Value::Text(value.to_owned()) }

impl Default for DisplaySettings { fn default() -> Self { Self::read(&Store::new()) } }
impl DisplaySettings {
    pub fn read(store: &Store) -> Self {
        Self {
            app_theme: text(store, "theme").and_then(|value| match value { "LIGHT" => Some(AppTheme::Light), "DARK" => Some(AppTheme::Dark), "FOLLOW_SYSTEM" => Some(AppTheme::FollowSystem), _ => None }).unwrap_or(AppTheme::FollowSystem),
            inbox: InboxSettings { sender_above_subject: boolean(store, "messageListSenderAboveSubject", false), threaded_view: boolean(store, "isThreadedViewEnabled", true) },
            visual: VisualSettings {
                auto_fit_width: boolean(store, "autofitWidth", true), expand_all_folders: boolean(store, "drawerExpandAllFolder", false),
                message_list: MessageListSettings { correspondent_names: boolean(store, "showCorrespondentNames", true), contact_name: boolean(store, "showContactName", false), contact_picture: boolean(store, "showContactPicture", true), preview_lines: integer(store, "messageListPreviewLines", 2), date_time_format: text(store, "messageListDateTimeFormat").and_then(DateTimeFormat::parse).unwrap_or(DateTimeFormat::Contextual) },
            },
            misc: MiscSettings { show_recent_changes: boolean(store, "showRecentChanges", true), show_setup_archive_folder_dialog: boolean(store, "shouldShowSetupArchiveFolderDialog", true) },
        }
    }
    pub fn encode(&self) -> Store {
        let list = &self.visual.message_list;
        let mut values = fixed_values();
        for (key, value) in [
            ("theme", string(self.app_theme.wire())),
            ("messageListSenderAboveSubject", Value::Bool(self.inbox.sender_above_subject)),
            ("isThreadedViewEnabled", Value::Bool(self.inbox.threaded_view)),
            ("autofitWidth", Value::Bool(self.visual.auto_fit_width)),
            ("drawerExpandAllFolder", Value::Bool(self.visual.expand_all_folders)),
            ("showCorrespondentNames", Value::Bool(list.correspondent_names)),
            ("showContactName", Value::Bool(list.contact_name)),
            ("showContactPicture", Value::Bool(list.contact_picture)),
            ("messageListPreviewLines", Value::Int(list.preview_lines)),
            ("messageListDateTimeFormat", string(list.date_time_format.wire())),
            ("showRecentChanges", Value::Bool(self.misc.show_recent_changes)),
            ("shouldShowSetupArchiveFolderDialog", Value::Bool(self.misc.show_setup_archive_folder_dialog)),
        ] { values.insert(key.to_owned(), value); }
        values
    }
    /// Field-wise diff preserves intervening writes to unrelated preferences.
    pub fn changes_from(&self, previous: &Self) -> Store {
        let old = previous.encode();
        self.encode().into_iter().filter(|(key, value)| old.get(key) != Some(value)).collect()
    }
    pub fn apply(&mut self, change: DisplayChange) {
        match change {
            DisplayChange::Theme(value) => self.app_theme = value,
            DisplayChange::SenderAboveSubject(value) => self.inbox.sender_above_subject = value,
            DisplayChange::ThreadedView(value) => self.inbox.threaded_view = value,
            DisplayChange::AutoFitWidth(value) => self.visual.auto_fit_width = value,
            DisplayChange::ExpandAllFolders(value) => self.visual.expand_all_folders = value,
            DisplayChange::CorrespondentNames(value) => self.visual.message_list.correspondent_names = value,
            DisplayChange::ContactName(value) => self.visual.message_list.contact_name = value,
            DisplayChange::ContactPicture(value) => self.visual.message_list.contact_picture = value,
            DisplayChange::PreviewLines(value) => self.visual.message_list.preview_lines = value,
            DisplayChange::DateTimeFormat(value) => self.visual.message_list.date_time_format = value,
            DisplayChange::ShowRecentChanges(value) => self.misc.show_recent_changes = value,
            DisplayChange::ShowSetupArchiveFolderDialog(value) => self.misc.show_setup_archive_folder_dialog = value,
        }
    }
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DisplayChange {
    Theme(AppTheme), SenderAboveSubject(bool), ThreadedView(bool), AutoFitWidth(bool), ExpandAllFolders(bool),
    CorrespondentNames(bool), ContactName(bool), ContactPicture(bool), PreviewLines(i32), DateTimeFormat(DateTimeFormat),
    ShowRecentChanges(bool), ShowSetupArchiveFolderDialog(bool),
}
/// Removed controls remain compatibility fields, never runtime options.
pub fn fixed_values() -> Store {
    let mut values = Store::new();
    for (key, value) in [
        ("language", string("")), ("fixedMessageViewTheme", Value::Bool(true)),
        ("messageViewTheme", string("USE_GLOBAL")), ("messageComposeTheme", string("USE_GLOBAL")),
        ("animations", string("FOLLOW_SYSTEM")), ("messageViewFixedWidthFont", Value::Bool(false)),
        ("messageViewBodyContentType", string("TEXT_HTML")), ("messageListDensity", string("Compact")),
        ("changeRegisteredNameColor", Value::Bool(false)), ("colorizeMissingContactPictures", Value::Bool(true)),
        ("isUseBackgroundAsUnreadIndicator", Value::Bool(true)), ("showComposeButtonOnMessageList", Value::Bool(true)),
        ("showStarredCount", Value::Bool(true)), ("messageListStars", Value::Bool(true)),
        ("messageViewDeleteActionVisible", Value::Bool(true)), ("messageViewArchiveActionVisible", Value::Bool(false)),
        ("messageViewMoveActionVisible", Value::Bool(false)), ("messageViewCopyActionVisible", Value::Bool(false)),
        ("messageViewSpamActionVisible", Value::Bool(false)),
    ] { values.insert(key.to_owned(), value); }
    values
}
pub fn normalization(store: &Store) -> Store { fixed_values().into_iter().filter(|(key, value)| store.get(key) != Some(value)).collect() }
