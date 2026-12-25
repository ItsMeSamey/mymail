//! Portable account snapshot and defaults. The adapter retains passwords, OAuth
//! state, usernames, certificate aliases, and platform-owned operations.

use alloc::{collections::BTreeMap, string::String, vec, vec::Vec};
use core::fmt;

pub use crate::notification::summary::NotificationLight;

pub const NO_OPENPGP_KEY: i64 = 0;
pub const UNASSIGNED_ACCOUNT_NUMBER: i32 = -1;
pub const DEFAULT_RINGTONE_URI: &str = "content://settings/system/notification_sound";

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum QuoteStyle {
    Prefix,
    Header,
}

#[cfg(any(feature = "compose-launch", test))]
impl From<QuoteStyle> for crate::compose_presentation::QuoteStyle {
    fn from(style: QuoteStyle) -> Self {
        match style {
            QuoteStyle::Prefix => Self::Prefix,
            QuoteStyle::Header => Self::Header,
        }
    }
}

#[repr(i32)]
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DeletePolicy {
    Never = 0,
    SevenDays = 1,
    OnDelete = 2,
    MarkAsRead = 3,
}

impl DeletePolicy {
    pub const fn from_setting(value: i32) -> Option<Self> {
        Some(match value {
            0 => Self::Never,
            1 => Self::SevenDays,
            2 => Self::OnDelete,
            3 => Self::MarkAsRead,
            _ => return None,
        })
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum FolderMode {
    None,
    All,
    FirstClass,
    FirstAndSecondClass,
    NotSecondClass,
}

#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub enum SortType {
    Date,
    Arrival,
    Subject,
    Sender,
    Unread,
    Flagged,
    Attachment,
}

impl SortType {
    pub const fn default_ascending(self) -> bool {
        !matches!(self, Self::Date | Self::Arrival)
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ShowPictures {
    Never,
    Always,
    OnlyFromContacts,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Expunge {
    Immediately,
    Manually,
    OnPoll,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MessageFormat {
    Text,
    Html,
    Auto,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SpecialFolderSelection {
    Automatic,
    Manual,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ConnectionSecurity {
    None,
    StartTlsRequired,
    SslTlsRequired,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AuthType {
    Plain,
    CramMd5,
    External,
    Xoauth2,
    None,
}

#[derive(Clone, Eq, PartialEq)]
pub struct ServerSettings {
    pub protocol: String,
    pub host: String,
    pub port: i32,
    pub connection_security: ConnectionSecurity,
    pub authentication_type: AuthType,
    // Keep the exact legacy option encoding, including missing vs null.
    pub auto_detect_namespace: Option<Option<String>>,
    pub path_prefix: Option<Option<String>>,
    pub use_compression: Option<Option<String>>,
    pub send_client_info: Option<Option<String>>,
    pub client_id_preset_key: Option<Option<String>>,
    pub client_id_custom_name: Option<Option<String>>,
    pub client_id_custom_version: Option<Option<String>>,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum AvatarType {
    Monogram,
    Image,
    Icon,
}

#[derive(Clone, Eq, PartialEq)]
pub struct Avatar {
    pub account_id: String,
    pub avatar_type: AvatarType,
    pub monogram: Option<String>,
    pub image_uri: Option<String>,
    pub icon_name: Option<String>,
}

impl Avatar {
    pub const PLACEHOLDER_IMAGE_URI: &'static str = "avatar_placeholder_uri";
}

#[derive(Clone, Eq, PartialEq)]
pub struct Profile {
    pub id: String,
    pub name: String,
    pub color: i32,
    pub avatar: Avatar,
}

#[derive(Clone, Default, Eq, PartialEq)]
pub struct Identity {
    pub description: Option<String>,
    pub name: Option<String>,
    pub email: Option<String>,
    pub signature: Option<String>,
    pub signature_use: bool,
    pub signature_is_html: bool,
    pub reply_to: Option<String>,
}

#[repr(i32)]
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum VibratePattern {
    Default = 0,
    Pattern1 = 1,
    Pattern2 = 2,
    Pattern3 = 3,
    Pattern4 = 4,
    Pattern5 = 5,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct NotificationVibration {
    pub enabled: bool,
    pub pattern: VibratePattern,
    pub repeat_count: i32,
}

impl Default for NotificationVibration {
    fn default() -> Self {
        Self { enabled: false, pattern: VibratePattern::Default, repeat_count: 5 }
    }
}

#[derive(Clone, Eq, PartialEq)]
pub struct NotificationSettings {
    pub ring_enabled: bool,
    pub ringtone: Option<String>,
    pub light: NotificationLight,
    pub vibration: NotificationVibration,
}

impl Default for NotificationSettings {
    fn default() -> Self {
        Self {
            ring_enabled: false,
            ringtone: None,
            light: NotificationLight::Disabled,
            vibration: NotificationVibration::default(),
        }
    }
}

#[derive(Clone, Eq, PartialEq)]
pub struct LegacyAccount {
    pub id: String,
    pub name: Option<String>,
    pub email: String,
    pub profile: Profile,
    pub delete_policy: DeletePolicy,
    pub incoming_server_settings: ServerSettings,
    pub outgoing_server_settings: ServerSettings,
    pub always_bcc: Option<String>,
    pub automatic_check_interval_minutes: i32,
    pub is_notify_new_mail: bool,
    pub folder_notify_new_mail_mode: FolderMode,
    pub is_notify_self_new_mail: bool,
    pub legacy_inbox_folder: Option<String>,
    pub imported_drafts_folder: Option<String>,
    pub imported_sent_folder: Option<String>,
    pub imported_trash_folder: Option<String>,
    pub imported_archive_folder: Option<String>,
    pub imported_spam_folder: Option<String>,
    pub inbox_folder_id: Option<i64>,
    pub drafts_folder_id: Option<i64>,
    pub sent_folder_id: Option<i64>,
    pub trash_folder_id: Option<i64>,
    pub archive_folder_id: Option<i64>,
    pub spam_folder_id: Option<i64>,
    pub drafts_folder_selection: SpecialFolderSelection,
    pub sent_folder_selection: SpecialFolderSelection,
    pub trash_folder_selection: SpecialFolderSelection,
    pub archive_folder_selection: SpecialFolderSelection,
    pub spam_folder_selection: SpecialFolderSelection,
    pub imported_auto_expand_folder: Option<String>,
    pub auto_expand_folder_id: Option<i64>,
    pub folder_display_mode: FolderMode,
    pub folder_sync_mode: FolderMode,
    pub folder_push_mode: FolderMode,
    pub account_number: i32,
    pub is_notify_sync: bool,
    pub sort_type: SortType,
    pub sort_ascending: BTreeMap<SortType, bool>,
    pub show_pictures: ShowPictures,
    pub is_signature_before_quoted_text: bool,
    pub expunge_policy: Expunge,
    pub max_push_folders: i32,
    pub idle_refresh_minutes: i32,
    pub use_compression: bool,
    pub is_send_client_info_enabled: bool,
    pub is_hide_user_agent: bool,
    pub is_hide_time_zone: bool,
    pub is_subscribed_folders_only: bool,
    pub maximum_auto_download_message_size: i32,
    pub message_format: MessageFormat,
    pub is_message_format_auto: bool,
    pub quote_style: QuoteStyle,
    pub is_sync_remote_deletions: bool,
    pub open_pgp_provider: Option<String>,
    pub open_pgp_key: i64,
    pub autocrypt_prefer_encrypt_mutual: bool,
    pub is_open_pgp_hide_sign_only: bool,
    pub is_open_pgp_encrypt_subject: bool,
    pub is_open_pgp_encrypt_all_drafts: bool,
    pub is_mark_message_as_read_on_delete: bool,
    pub is_remote_search_full_text: bool,
    pub remote_search_num_results: i32,
    pub is_upload_sent_messages: bool,
    pub last_sync_time: i64,
    pub last_folder_list_refresh_time: i64,
    pub is_finished_setup: bool,
    pub messages_notification_channel_version: i32,
    pub identities: Vec<Identity>,
    pub notification_settings: NotificationSettings,
    // Legacy data-class copies retain these snapshots when replacing identities.
    pub sender_name: Option<String>,
    pub signature_use: bool,
    pub signature: Option<String>,
    pub signature_is_html: bool,
    pub should_migrate_to_oauth: bool,
    pub folder_path_delimiter: String,
    pub removal_id: Option<String>,
}

impl fmt::Debug for LegacyAccount {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("LegacyAccount").finish_non_exhaustive()
    }
}

impl LegacyAccount {
    pub fn new(
        id: String,
        name: Option<String>,
        email: String,
        profile: Profile,
        incoming_server_settings: ServerSettings,
        outgoing_server_settings: ServerSettings,
        identities: Vec<Identity>,
    ) -> Self {
        let primary = identities.first();
        Self {
            id,
            name,
            email,
            profile,
            incoming_server_settings,
            outgoing_server_settings,
            delete_policy: DeletePolicy::Never,
            always_bcc: None,
            automatic_check_interval_minutes: 0,
            is_notify_new_mail: false,
            folder_notify_new_mail_mode: FolderMode::All,
            is_notify_self_new_mail: false,
            legacy_inbox_folder: None,
            imported_drafts_folder: None,
            imported_sent_folder: None,
            imported_trash_folder: None,
            imported_archive_folder: None,
            imported_spam_folder: None,
            inbox_folder_id: None,
            drafts_folder_id: None,
            sent_folder_id: None,
            trash_folder_id: None,
            archive_folder_id: None,
            spam_folder_id: None,
            drafts_folder_selection: SpecialFolderSelection::Automatic,
            sent_folder_selection: SpecialFolderSelection::Automatic,
            trash_folder_selection: SpecialFolderSelection::Automatic,
            archive_folder_selection: SpecialFolderSelection::Automatic,
            spam_folder_selection: SpecialFolderSelection::Automatic,
            imported_auto_expand_folder: None,
            auto_expand_folder_id: None,
            folder_display_mode: FolderMode::NotSecondClass,
            folder_sync_mode: FolderMode::FirstClass,
            folder_push_mode: FolderMode::None,
            account_number: 0,
            is_notify_sync: false,
            sort_type: SortType::Date,
            sort_ascending: BTreeMap::new(),
            show_pictures: ShowPictures::Never,
            is_signature_before_quoted_text: false,
            expunge_policy: Expunge::Immediately,
            max_push_folders: 0,
            idle_refresh_minutes: 0,
            use_compression: true,
            is_send_client_info_enabled: true,
            is_hide_user_agent: false,
            is_hide_time_zone: false,
            is_subscribed_folders_only: false,
            maximum_auto_download_message_size: 0,
            message_format: MessageFormat::Html,
            is_message_format_auto: false,
            quote_style: QuoteStyle::Prefix,
            is_sync_remote_deletions: false,
            open_pgp_provider: None,
            open_pgp_key: NO_OPENPGP_KEY,
            autocrypt_prefer_encrypt_mutual: false,
            is_open_pgp_hide_sign_only: false,
            is_open_pgp_encrypt_subject: false,
            is_open_pgp_encrypt_all_drafts: false,
            is_mark_message_as_read_on_delete: false,
            is_remote_search_full_text: false,
            remote_search_num_results: 0,
            is_upload_sent_messages: false,
            last_sync_time: 0,
            last_folder_list_refresh_time: 0,
            is_finished_setup: false,
            messages_notification_channel_version: 0,
            notification_settings: NotificationSettings::default(),
            sender_name: primary.and_then(|identity| identity.name.clone()),
            signature_use: primary.is_some_and(|identity| identity.signature_use),
            signature: primary.and_then(|identity| identity.signature.clone()),
            signature_is_html: primary.is_some_and(|identity| identity.signature_is_html),
            identities,
            should_migrate_to_oauth: false,
            folder_path_delimiter: "/".into(),
            removal_id: None,
        }
    }

    /// Apply DefaultAccountDefaultsProvider's creation-only overrides. The
    /// identity description is provided by the localized host resource owner.
    pub fn apply_creation_defaults(&mut self, identity_description: String) {
        self.automatic_check_interval_minutes = super::preferences::SYNC_MINUTES;
        self.account_number = UNASSIGNED_ACCOUNT_NUMBER;
        self.is_notify_new_mail = super::preferences::NOTIFY_ON_CREATION;
        self.folder_notify_new_mail_mode = FolderMode::All;
        self.is_notify_self_new_mail = true;
        self.messages_notification_channel_version = 0;
        self.folder_display_mode = FolderMode::NotSecondClass;
        self.folder_sync_mode = FolderMode::FirstClass;
        self.folder_push_mode = FolderMode::None;
        self.sort_type = SortType::Date;
        self.sort_ascending = BTreeMap::from([(SortType::Date, false)]);
        self.show_pictures = ShowPictures::Never;
        self.is_signature_before_quoted_text = false;
        self.expunge_policy = Expunge::Immediately;
        self.imported_auto_expand_folder = None;
        self.legacy_inbox_folder = None;
        self.max_push_folders = super::preferences::PUSH_LIMIT;
        self.is_subscribed_folders_only = false;
        self.quote_style = QuoteStyle::Prefix;
        self.is_sync_remote_deletions = true;
        self.open_pgp_key = NO_OPENPGP_KEY;
        self.is_remote_search_full_text = false;
        self.remote_search_num_results = super::preferences::SEARCH_LIMIT;
        self.is_upload_sent_messages = true;
        self.last_sync_time = 0;
        self.last_folder_list_refresh_time = 0;
        self.archive_folder_selection = SpecialFolderSelection::Automatic;
        self.drafts_folder_selection = SpecialFolderSelection::Automatic;
        self.sent_folder_selection = SpecialFolderSelection::Automatic;
        self.spam_folder_selection = SpecialFolderSelection::Automatic;
        self.trash_folder_selection = SpecialFolderSelection::Automatic;
        self.identities = vec![Identity {
            description: Some(identity_description),
            ..Identity::default()
        }];
        self.notification_settings = NotificationSettings {
            ring_enabled: true,
            ringtone: Some(DEFAULT_RINGTONE_URI.into()),
            ..NotificationSettings::default()
        };
        FixedAccountSettings::apply(self);
    }

    pub fn is_sort_ascending(&self, sort: SortType) -> bool {
        self.sort_ascending.get(&sort).copied().unwrap_or_else(|| sort.default_ascending())
    }

    pub fn has_drafts_folder(&self) -> bool { self.drafts_folder_id.is_some() }
    pub fn has_sent_folder(&self) -> bool { self.sent_folder_id.is_some() }
    pub fn has_trash_folder(&self) -> bool { self.trash_folder_id.is_some() }
    pub fn has_archive_folder(&self) -> bool { self.archive_folder_id.is_some() }
    pub fn has_spam_folder(&self) -> bool { self.spam_folder_id.is_some() }
    pub fn is_open_pgp_provider_configured(&self) -> bool { self.open_pgp_provider.is_some() }
    pub fn has_open_pgp_key(&self) -> bool { self.open_pgp_key != NO_OPENPGP_KEY }
    pub fn is_incoming_server_pop3(&self) -> bool { self.incoming_server_settings.protocol == "pop3" }

    pub fn get_identity(&self, index: usize) -> Option<&Identity> {
        self.identities.get(index)
    }

    pub fn is_an_identity(&self, email: &str, personal: Option<&str>) -> bool {
        self.find_identity(email, personal).is_some()
    }

    pub fn find_identity(&self, email: &str, personal: Option<&str>) -> Option<&Identity> {
        let mut first_email_match = None;
        for identity in &self.identities {
            if !identity.email.as_deref().is_some_and(|candidate| equal_ignore_case(candidate, email)) {
                continue;
            }
            let same_personal = match (identity.name.as_deref(), personal) {
                (None, None) => true,
                (Some(a), Some(b)) => equal_ignore_case(a, b),
                _ => false,
            };
            if same_personal {
                return Some(identity);
            }
            first_email_match.get_or_insert(identity);
        }
        first_email_match
    }
}

/// Kotlin's case-insensitive string comparison works on UTF-16 code units and
/// does not expand a character into several characters (e.g. ß into SS).
fn equal_ignore_case(a: &str, b: &str) -> bool {
    if a == b {
        return true;
    }
    if a.is_ascii() && b.is_ascii() {
        return a.eq_ignore_ascii_case(b);
    }
    let mut b = b.encode_utf16();
    a.encode_utf16().all(|a| b.next().is_some_and(|b| {
        a == b || match (char::from_u32(a.into()), char::from_u32(b.into())) {
            (Some(a), Some(b)) => {
                let upper_a = simple_upper(a);
                let upper_b = simple_upper(b);
                upper_a == upper_b || simple_lower(upper_a) == simple_lower(upper_b)
            }
            _ => false,
        }
    })) && b.next().is_none()
}

fn simple_upper(c: char) -> char {
    let mut mapped = c.to_uppercase();
    match (mapped.next(), mapped.next()) {
        (Some(mapped), None) => mapped,
        _ => match c {
            '\u{1f80}'..='\u{1f87}' | '\u{1f90}'..='\u{1f97}' | '\u{1fa0}'..='\u{1fa7}' =>
                char::from_u32(u32::from(c) + 8).unwrap_or(c),
            '\u{1fb3}' => '\u{1fbc}',
            '\u{1fc3}' => '\u{1fcc}',
            '\u{1ff3}' => '\u{1ffc}',
            _ => c,
        },
    }
}

fn simple_lower(c: char) -> char {
    if c == '\u{0130}' { 'i' } else { c.to_lowercase().next().unwrap_or(c) }
}

pub struct FixedAccountSettings;

impl FixedAccountSettings {
    pub const ALL_MESSAGES: i32 = 0;
    pub const ALL_DATES: i32 = -1;
    pub const IDLE_REFRESH_MINUTES: i32 = 24;
    pub const MAXIMUM_AUTO_DOWNLOAD_MESSAGE_SIZE: i32 = 131_072;
    pub const DELETE_POLICY: DeletePolicy = DeletePolicy::OnDelete;
    pub const MARK_READ_WHEN_DELETED: bool = true;
    pub const ALWAYS_SHOW_CC_BCC: bool = false;
    pub const NOTIFY_CONTACTS_ONLY: bool = false;
    pub const IGNORE_CHAT: bool = false;
    pub const NOTIFY_SYNC: bool = false;

    pub fn apply(account: &mut LegacyAccount) {
        account.maximum_auto_download_message_size = Self::MAXIMUM_AUTO_DOWNLOAD_MESSAGE_SIZE;
        account.idle_refresh_minutes = Self::IDLE_REFRESH_MINUTES;
        account.delete_policy = Self::DELETE_POLICY;
        account.is_mark_message_as_read_on_delete = Self::MARK_READ_WHEN_DELETED;
        account.message_format = MessageFormat::Html;
        account.is_message_format_auto = false;
        account.is_notify_sync = Self::NOTIFY_SYNC;
    }

    /// Existing storage/backup keys. The owner applies these with the rest of
    /// the account transaction; this table does not write data.
    pub const STORAGE_VALUES: &'static [(&'static str, &'static str)] = &[
        ("displayCount", "0"),
        ("maximumPolledMessageAge", "-1"),
        ("maximumAutoDownloadMessageSize", "131072"),
        ("idleRefreshMinutes", "24"),
        ("deletePolicy", "2"),
        ("markMessageAsReadOnDelete", "true"),
        ("messageFormat", "HTML"),
        ("messageReadReceipt", "false"),
        ("defaultQuotedTextShown", "true"),
        ("quotePrefix", ">"),
        ("replyAfterQuote", "false"),
        ("stripSignature", "true"),
        ("alwaysShowCcBcc", "false"),
        ("notifyContactsMailOnly", "false"),
        ("ignoreChatMessages", "false"),
        ("notifyMailCheck", "false"),
    ];
}
