//! Effective app-wide preferences and their legacy backup keys.

use alloc::{borrow::ToOwned, string::String, vec::Vec};
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Group {
    DisplayCore,
    DisplayVisual,
    DisplayInbox,
    MessageList,
    Network,
    Interaction,
    Notification,
    Debugging,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Value {
    Boolean(bool),
    SystemLanguage,
    GlobalTheme,
    SystemAnimations,
    CompactDensity,
    HtmlBody,
    BackgroundAlways,
    LockScreenMessageCount,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Target {
    Setting(Group, &'static str),
    ReleaseSetting(Group, &'static str),
    Stored(Group),
    ReaderShortcut,
    StorageOnly,
}

#[derive(Clone, Copy, Debug)]
pub struct Preference {
    pub target: Target,
    pub key: &'static str,
    pub value: Value,
}

impl Preference {
    pub const fn applies(self, is_debug_build: bool) -> bool {
        !is_debug_build || !matches!(self.target, Target::ReleaseSetting(..))
    }
}

const fn fixed(target: Target, key: &'static str, value: Value) -> Preference {
    Preference { target, key, value }
}

use Group::*;
use Target::*;
use Value::*;

impl Value {
    /// String representation consumed by existing preference storage and backup converters.
    pub const fn wire(self) -> &'static str {
        match self {
            Boolean(true) => "true",
            Boolean(false) => "false",
            SystemLanguage => "",
            GlobalTheme => "USE_GLOBAL",
            SystemAnimations => "FOLLOW_SYSTEM",
            CompactDensity => "Compact",
            HtmlBody => "TEXT_HTML",
            BackgroundAlways => "ALWAYS",
            LockScreenMessageCount => "MESSAGE_COUNT",
        }
    }
}

/// One projection for runtime normalization, stored preferences, and settings import/export.
pub fn preferences(is_debug_build: bool) -> impl Iterator<Item = Preference> {
    FIXED
        .iter()
        .copied()
        .filter(move |pref| pref.applies(is_debug_build))
}

pub fn fixed_value(key: &str, is_debug_build: bool) -> Option<&'static str> {
    preferences(is_debug_build)
        .find(|pref| pref.key == key)
        .map(|pref| pref.value.wire())
}

pub const FIXED: &[Preference] = &[
    // Retained backup keys. Only the application theme is an editable display-core value.
    fixed(Stored(DisplayCore), "language", SystemLanguage),
    fixed(Stored(DisplayCore), "fixedMessageViewTheme", Boolean(true)),
    fixed(Stored(DisplayCore), "messageViewTheme", GlobalTheme),
    fixed(Stored(DisplayCore), "messageComposeTheme", GlobalTheme),
    fixed(Stored(DisplayVisual), "animations", SystemAnimations),
    fixed(Stored(MessageList), "messageListDensity", CompactDensity),
    fixed(Stored(MessageList), "isUseBackgroundAsUnreadIndicator", Boolean(true)),
    fixed(StorageOnly, "showUnifiedInbox", Boolean(true)),
    fixed(Stored(DisplayInbox), "showComposeButtonOnMessageList", Boolean(true)),
    fixed(Stored(DisplayInbox), "showStarredCount", Boolean(true)),
    fixed(Stored(DisplayInbox), "messageListStars", Boolean(true)),
    fixed(Stored(MessageList), "colorizeMissingContactPictures", Boolean(true)),
    // Backup v30 stores individual reader shortcuts. Refile owns its actions in a submenu.
    fixed(ReaderShortcut, "messageViewDeleteActionVisible", Boolean(true)),
    fixed(ReaderShortcut, "messageViewArchiveActionVisible", Boolean(false)),
    fixed(ReaderShortcut, "messageViewMoveActionVisible", Boolean(false)),
    fixed(ReaderShortcut, "messageViewCopyActionVisible", Boolean(false)),
    fixed(ReaderShortcut, "messageViewSpamActionVisible", Boolean(false)),
    fixed(Stored(DisplayVisual), "messageViewFixedWidthFont", Boolean(false)),
    fixed(Stored(DisplayVisual), "messageViewBodyContentType", HtmlBody),
    fixed(Stored(MessageList), "changeRegisteredNameColor", Boolean(false)),
    fixed(Setting(Network, "backgroundOps"), "backgroundOperations", BackgroundAlways),
    fixed(Stored(Interaction), "useVolumeKeysForNavigation", Boolean(false)),
    fixed(Setting(Notification, "isQuietTimeEnabled"), "quietTimeEnabled", Boolean(false)),
    fixed(Setting(Notification, "isNotificationDuringQuietTimeEnabled"), "notificationDuringQuietTimeEnabled", Boolean(true)),
    fixed(Setting(Notification, "isSummaryDeleteActionEnabled"), "isSummaryDeleteActionEnabled", Boolean(true)),
    fixed(Setting(Notification, "isShowContactPictureInNotification"), "showContactPictureInNotification", Boolean(true)),
    fixed(Setting(Notification, "lockScreenNotificationVisibility"), "lockScreenNotificationVisibility", LockScreenMessageCount),
    fixed(Setting(Debugging, "isSensitiveLoggingEnabled"), "enableSensitiveLogging", Boolean(false)),
    fixed(ReleaseSetting(Debugging, "isDebugLoggingEnabled"), "enableDebugLogging", Boolean(false)),
    fixed(ReleaseSetting(Debugging, "isSyncLoggingEnabled"), "enableSyncDebugLogging", Boolean(false)),
];

/// Privacy fields retained in current storage and compatible backups. Only the
/// incognito keyboard field is exposed by the general-settings screen.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct PrivacySettings {
    pub hide_time_zone: bool,
    pub hide_user_agent: bool,
    pub incognito_keyboard: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PrivacyKey { HideTimeZone, HideUserAgent, IncognitoKeyboard }

impl PrivacyKey {
    pub const ALL: [Self; 3] = [Self::HideTimeZone, Self::HideUserAgent, Self::IncognitoKeyboard];
    pub const fn wire(self) -> &'static str {
        match self {
            Self::HideTimeZone => "hideTimeZone",
            Self::HideUserAgent => "hideUserAgent",
            Self::IncognitoKeyboard => "incognitoKeyboard",
        }
    }
}

impl PrivacySettings {
    pub fn load(mut read: impl FnMut(&str) -> Option<bool>) -> Self {
        Self {
            hide_time_zone: read(PrivacyKey::HideTimeZone.wire()).unwrap_or(false),
            hide_user_agent: read(PrivacyKey::HideUserAgent.wire()).unwrap_or(false),
            incognito_keyboard: read(PrivacyKey::IncognitoKeyboard.wire()).unwrap_or(false),
        }
    }
    pub const fn value(self, key: PrivacyKey) -> bool {
        match key {
            PrivacyKey::HideTimeZone => self.hide_time_zone,
            PrivacyKey::HideUserAgent => self.hide_user_agent,
            PrivacyKey::IncognitoKeyboard => self.incognito_keyboard,
        }
    }
    pub fn set(&mut self, key: PrivacyKey, value: bool) {
        match key {
            PrivacyKey::HideTimeZone => self.hide_time_zone = value,
            PrivacyKey::HideUserAgent => self.hide_user_agent = value,
            PrivacyKey::IncognitoKeyboard => self.incognito_keyboard = value,
        }
    }
    /// Emit only fields actually edited; concurrent changes to other fields are preserved.
    pub fn changes(self, previous: Self) -> Vec<(&'static str, bool)> {
        PrivacyKey::ALL.into_iter().filter_map(|key| {
            (self.value(key) != previous.value(key)).then_some((key.wire(), self.value(key)))
        }).collect()
    }
}

/// The build flag comes from the host, never imported preferences. Sensitive
/// logging is not configurable even in debug builds.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct DebuggingSettings {
    pub debug_logging: bool,
    pub sync_logging: bool,
}

impl DebuggingSettings {
    pub fn load(is_debug_build: bool, mut read: impl FnMut(&str) -> Option<bool>) -> Self {
        Self {
            debug_logging: read("enableDebugLogging").unwrap_or(is_debug_build),
            sync_logging: read("enableSyncDebugLogging").unwrap_or(false),
        }.normalized(is_debug_build)
    }
    pub const fn normalized(self, is_debug_build: bool) -> Self {
        Self { debug_logging: is_debug_build && self.debug_logging, sync_logging: is_debug_build && self.sync_logging }
    }
    pub const fn sensitive_logging(self) -> bool { false }
    pub fn changes(self, previous: Self, is_debug_build: bool) -> Vec<(&'static str, bool)> {
        let next = self.normalized(is_debug_build);
        let previous = previous.normalized(is_debug_build);
        let mut writes = Vec::new();
        if next.debug_logging != previous.debug_logging { writes.push(("enableDebugLogging", next.debug_logging)); }
        if next.sync_logging != previous.sync_logging { writes.push(("enableSyncDebugLogging", next.sync_logging)); }
        // Policy writes must repair old/imported preferences even without an editable change.
        writes.push(("enableSensitiveLogging", false));
        if !is_debug_build {
            writes.push(("enableDebugLogging", false));
            writes.push(("enableSyncDebugLogging", false));
        }
        writes
    }
}

/// Normalize only recognized global compatibility keys, leaving unrelated
/// account/provider entries untouched. Callers own atomic persistence.
pub fn normalize_storage(
    values: &mut alloc::collections::BTreeMap<String, String>,
    is_debug_build: bool,
) {
    for preference in preferences(is_debug_build) {
        values.insert(preference.key.to_owned(), preference.value.wire().to_owned());
    }
}
