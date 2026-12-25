//! Account settings presentation metadata. The host resolves localization and
//! supplies current facts; this module never loads or mutates an account.

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ControlKind {
    Avatar,
    Text,
    Toggle,
    Choice,
    Action,
    KeyPicker,
    Status,
    Disclosure,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct Control {
    pub key: &'static str,
    pub title: &'static str,
    pub group: Option<&'static str>,
    pub icon: Option<&'static str>,
    pub kind: ControlKind,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct OptionRow {
    pub value: &'static str,
    pub label: &'static str,
}

pub const ACCOUNT_SETTINGS: &[Control] = &[
    Control { key: "general", title: "account_settings_avatar", group: None, icon: None, kind: ControlKind::Avatar },
    Control { key: "account_description", title: "account_settings_account_name", group: None, icon: None, kind: ControlKind::Text },
    Control { key: "show_pictures_enum", title: "account_settings_show_pictures_label", group: Some("account_settings_mail"), icon: None, kind: ControlKind::Choice },
    Control { key: "account_remote_search_num_results", title: "account_settings_remote_search_num_label", group: Some("account_settings_mail"), icon: None, kind: ControlKind::Choice },
    Control { key: "composition_defaults", title: "account_settings_composition_label", group: Some("account_settings_mail"), icon: Some("ic_edit"), kind: ControlKind::Action },
    Control { key: "manage_identities", title: "manage_identities_title", group: Some("account_settings_mail"), icon: Some("ic_person"), kind: ControlKind::Action },
    Control { key: "quote_style", title: "account_settings_quote_style_label", group: Some("account_settings_mail"), icon: None, kind: ControlKind::Choice },
    Control { key: "outgoing_server", title: "account_server_settings_outgoing_top_bar_title", group: Some("account_settings_mail"), icon: Some("ic_sent_folder"), kind: ControlKind::Action },
    Control { key: "account_notify", title: "account_settings_notify_label", group: Some("account_settings_sync_and_notifications"), icon: Some("ic_notifications"), kind: ControlKind::Toggle },
    Control { key: "account_notify_self", title: "account_settings_notify_self_label", group: Some("account_settings_sync_and_notifications"), icon: None, kind: ControlKind::Toggle },
    Control { key: "system_notifications_disabled", title: "account_notifications_blocked", group: Some("account_settings_sync_and_notifications"), icon: None, kind: ControlKind::Action },
    Control { key: "folders", title: "account_settings_manage_folders", group: Some("account_settings_sync_and_notifications"), icon: Some("ic_folder"), kind: ControlKind::Action },
    Control { key: "account_check_frequency", title: "account_settings_mail_check_frequency_label", group: Some("account_settings_sync_and_notifications"), icon: None, kind: ControlKind::Choice },
    Control { key: "retry_poll_scheduling", title: "account_settings_retry_poll_scheduling", group: Some("account_settings_sync_and_notifications"), icon: Some("ic_sync"), kind: ControlKind::Action },
    Control { key: "incoming_server", title: "account_server_settings_incoming_top_bar_title", group: Some("account_settings_sync_and_notifications"), icon: Some("ic_mail"), kind: ControlKind::Action },
    Control { key: "send_client_info", title: "account_server_settings_incoming_imap_send_client_info_label", group: Some("privacy_preferences"), icon: Some("ic_person"), kind: ControlKind::Toggle },
    Control { key: "account_client_identity", title: "account_server_settings_client_profile", group: Some("privacy_preferences"), icon: None, kind: ControlKind::Choice },
    Control { key: "edit_custom_client", title: "account_settings_edit_custom_client", group: Some("privacy_preferences"), icon: None, kind: ControlKind::Action },
    Control { key: "account_hide_mail_client", title: "global_settings_privacy_hide_useragent", group: Some("privacy_preferences"), icon: None, kind: ControlKind::Toggle },
    Control { key: "account_hide_timezone", title: "global_settings_privacy_hide_timezone", group: Some("privacy_preferences"), icon: None, kind: ControlKind::Toggle },
    Control { key: "openpgp_provider", title: "account_settings_crypto", group: Some("privacy_preferences"), icon: None, kind: ControlKind::Toggle },
    Control { key: "openpgp_key", title: "account_settings_crypto_key", group: Some("privacy_preferences"), icon: None, kind: ControlKind::KeyPicker },
    Control { key: "autocrypt_prefer_encrypt", title: "account_settings_crypto_prefer_encrypt", group: Some("privacy_preferences"), icon: None, kind: ControlKind::Toggle },
    Control { key: "openpgp_hide_sign_only", title: "account_settings_crypto_hide_sign_only", group: Some("privacy_preferences"), icon: None, kind: ControlKind::Toggle },
    Control { key: "openpgp_encrypt_subject", title: "account_settings_crypto_encrypt_subject", group: Some("privacy_preferences"), icon: None, kind: ControlKind::Toggle },
    Control { key: "openpgp_encrypt_all_drafts", title: "account_settings_crypto_encrypt_all_drafts", group: Some("privacy_preferences"), icon: None, kind: ControlKind::Toggle },
    Control { key: "autocrypt_transfer", title: "ac_transfer_setting_title", group: Some("privacy_preferences"), icon: None, kind: ControlKind::Action },
];

pub const ACCOUNT_SETTINGS_FOLDERS: &[Control] = &[
    Control { key: "folder_list_status", title: "special_folders_loading", group: None, icon: None, kind: ControlKind::Status },
    Control { key: "subscribed_folders_only", title: "account_setup_incoming_subscribed_folders_only_label", group: None, icon: None, kind: ControlKind::Toggle },
    Control { key: "auto_select_folder", title: "account_setup_auto_select_folder", group: None, icon: Some("ic_folder_special"), kind: ControlKind::Choice },
    Control { key: "folder_assignments", title: "show_folder_assignments", group: None, icon: Some("ic_expand_more"), kind: ControlKind::Disclosure },
    Control { key: "folder_role_selector", title: "folder_assignment_role", group: None, icon: None, kind: ControlKind::Choice },
    Control { key: "archive_folder", title: "unread_widget_folder_title", group: None, icon: Some("ic_archive"), kind: ControlKind::Choice },
    Control { key: "drafts_folder", title: "unread_widget_folder_title", group: None, icon: Some("ic_draft"), kind: ControlKind::Choice },
    Control { key: "sent_folder", title: "unread_widget_folder_title", group: None, icon: Some("ic_send"), kind: ControlKind::Choice },
    Control { key: "spam_folder", title: "unread_widget_folder_title", group: None, icon: Some("ic_report"), kind: ControlKind::Choice },
    Control { key: "trash_folder", title: "unread_widget_folder_title", group: None, icon: Some("ic_delete"), kind: ControlKind::Choice },
];

pub const ACCOUNT_SETTINGS_OPENPGP: &[Control] = &[
    Control { key: "openpgp_provider", title: "account_settings_crypto_app", group: None, icon: None, kind: ControlKind::Toggle },
    Control { key: "openpgp_key", title: "account_settings_crypto_key", group: None, icon: None, kind: ControlKind::KeyPicker },
    Control { key: "autocrypt_prefer_encrypt", title: "account_settings_crypto_prefer_encrypt", group: None, icon: None, kind: ControlKind::Toggle },
    Control { key: "openpgp_hide_sign_only", title: "account_settings_crypto_hide_sign_only", group: None, icon: None, kind: ControlKind::Toggle },
    Control { key: "openpgp_encrypt_subject", title: "account_settings_crypto_encrypt_subject", group: None, icon: None, kind: ControlKind::Toggle },
    Control { key: "openpgp_encrypt_all_drafts", title: "account_settings_crypto_encrypt_all_drafts", group: None, icon: None, kind: ControlKind::Toggle },
    Control { key: "autocrypt_transfer", title: "ac_transfer_setting_title", group: None, icon: None, kind: ControlKind::Action },
];

pub const DELETE_ACCOUNT: Control =
    Control { key: "delete_account", title: "remove_account_action", group: None, icon: Some("ic_delete"), kind: ControlKind::Action };

/// Complete option catalog for controls with fixed resource-backed choices.
pub fn fixed_options(key: &str) -> Option<&'static [OptionRow]> {
    let options: &'static [OptionRow] = match key {
        "show_pictures_enum" => &[
            OptionRow { value: "NEVER", label: "account_settings_show_pictures_never" },
            OptionRow { value: "ONLY_FROM_CONTACTS", label: "account_settings_show_pictures_only_from_contacts" },
            OptionRow { value: "ALWAYS", label: "account_settings_show_pictures_always" },
        ],
        "account_remote_search_num_results" => &[
            OptionRow { value: "10", label: "account_settings_remote_search_num_results_entries_10" },
            OptionRow { value: "25", label: "account_settings_remote_search_num_results_entries_25" },
            OptionRow { value: "50", label: "account_settings_remote_search_num_results_entries_50" },
            OptionRow { value: "100", label: "account_settings_remote_search_num_results_entries_100" },
            OptionRow { value: "250", label: "account_settings_remote_search_num_results_entries_250" },
            OptionRow { value: "500", label: "account_settings_remote_search_num_results_entries_500" },
            OptionRow { value: "1000", label: "account_settings_remote_search_num_results_entries_1000" },
            OptionRow { value: "0", label: "account_settings_remote_search_num_results_entries_all" },
        ],
        "quote_style" => &[
            OptionRow { value: "PREFIX", label: "account_settings_quote_style_prefix" },
            OptionRow { value: "HEADER", label: "account_settings_quote_style_header" },
        ],
        "account_check_frequency" => &[
            OptionRow { value: "-1", label: "account_settings_options_mail_check_frequency_never" },
            OptionRow { value: "15", label: "account_settings_options_mail_check_frequency_15min" },
            OptionRow { value: "30", label: "account_settings_options_mail_check_frequency_30min" },
            OptionRow { value: "60", label: "account_settings_options_mail_check_frequency_1hour" },
            OptionRow { value: "120", label: "account_settings_options_mail_check_frequency_2hour" },
            OptionRow { value: "180", label: "account_settings_options_mail_check_frequency_3hour" },
            OptionRow { value: "360", label: "account_settings_options_mail_check_frequency_6hour" },
            OptionRow { value: "720", label: "account_settings_options_mail_check_frequency_12hour" },
            OptionRow { value: "1440", label: "account_settings_options_mail_check_frequency_24hour" },
        ],
        _ => return None,
    };
    Some(options)
}

pub const MOBILE_CLIENT_PROFILE: &str = "thunderbird_mobile";
pub const DESKTOP_CLIENT_PROFILE: &str = "thunderbird_desktop";
pub const CUSTOM_CLIENT_PROFILE: &str = "custom";

pub fn selected_client_profile(stored: Option<&str>) -> &str {
    match stored {
        None | Some("" | "default") => MOBILE_CLIENT_PROFILE,
        Some(key) => key,
    }
}

pub fn client_profile_label(key: &str) -> &'static str {
    match key {
        MOBILE_CLIENT_PROFILE => "account_server_settings_client_mobile",
        DESKTOP_CLIENT_PROFILE => "account_server_settings_client_desktop",
        CUSTOM_CLIENT_PROFILE => "account_server_settings_client_custom",
        _ => "account_settings_client_identity_unknown",
    }
}

pub fn offered_client_profiles(host: &str) -> &'static [&'static str] {
    let host = host.trim().to_ascii_lowercase();
    if host == "aol.com" || host.ends_with(".aol.com") {
        &[MOBILE_CLIENT_PROFILE, CUSTOM_CLIENT_PROFILE]
    } else {
        &[MOBILE_CLIENT_PROFILE, DESKTOP_CLIENT_PROFILE, CUSTOM_CLIENT_PROFILE]
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum FolderStatus {
    Hidden,
    BothFailed,
    ChoicesFailed,
    ListFailed,
    Loading,
    Empty,
    NoMatches,
}

impl FolderStatus {
    pub fn title(self) -> Option<&'static str> {
        Some(match self {
            Self::Hidden => return None,
            Self::BothFailed => "special_folders_unavailable",
            Self::ChoicesFailed => "folder_choices_unavailable",
            Self::ListFailed => "folder_list_unavailable",
            Self::Loading => "special_folders_loading",
            Self::Empty => "folder_list_empty",
            Self::NoMatches => "folder_list_no_matches",
        })
    }

    pub fn retry_choices(self) -> bool {
        matches!(self, Self::BothFailed | Self::ChoicesFailed)
    }

    pub fn retry_list(self) -> bool {
        matches!(self, Self::BothFailed | Self::ListFailed)
    }
}

#[derive(Clone, Copy, Debug)]
pub struct ControlFacts<'a> {
    pub notify_new_mail: bool,
    pub system_notifications_enabled: bool,
    /// The pending choice is displayed in preference to the saved interval.
    pub pending_poll_minutes: Option<i32>,
    pub imap: bool,
    pub send_client_info: bool,
    pub hide_mail_client: bool,
    pub client_profile: Option<&'a str>,
    pub pgp_provider_available: bool,
    pub pgp_key_configured: bool,
    pub folders_shown: bool,
    pub supports_subscriptions: bool,
    pub folder_disclosure_visible: bool,
    pub folder_assignments_expanded: bool,
    pub editing_folder_assignments: bool,
    pub active_folder_role_key: &'a str,
    pub folder_choices_ready: bool,
    pub folder_status: FolderStatus,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ControlState {
    pub visible: bool,
    pub enabled: bool,
}

impl ControlFacts<'_> {
    pub fn state(&self, control: &Control) -> ControlState {
        let profile_visible = !self.imap || (self.send_client_info && !self.hide_mail_client);
        let visible = match control.key {
            "account_notify_self" => self.notify_new_mail,
            "system_notifications_disabled" => self.notify_new_mail && !self.system_notifications_enabled,
            "retry_poll_scheduling" => self.pending_poll_minutes.is_some(),
            "send_client_info" => self.imap,
            "account_client_identity" => profile_visible,
            "edit_custom_client" => profile_visible
                && selected_client_profile(self.client_profile) == CUSTOM_CLIENT_PROFILE,
            "openpgp_key" => self.pgp_provider_available,
            "autocrypt_prefer_encrypt" | "openpgp_hide_sign_only" | "openpgp_encrypt_subject"
            | "openpgp_encrypt_all_drafts" | "autocrypt_transfer" =>
                self.pgp_provider_available && self.pgp_key_configured,
            "folder_list_status" => self.folder_status.title().is_some(),
            "subscribed_folders_only" => self.folders_shown && self.supports_subscriptions,
            "auto_select_folder" => self.folders_shown,
            "folder_assignments" => self.folder_disclosure_visible,
            "folder_role_selector" => self.editing_folder_assignments,
            "archive_folder" | "drafts_folder" | "sent_folder" | "spam_folder" | "trash_folder" =>
                self.editing_folder_assignments && control.key == self.active_folder_role_key,
            _ => true,
        };
        let enabled = visible && match control.key {
            "send_client_info" => !self.hide_mail_client,
            "folder_list_status" => self.folder_status.retry_choices() || self.folder_status.retry_list(),
            "auto_select_folder" | "archive_folder" | "drafts_folder" | "sent_folder"
            | "spam_folder" | "trash_folder" => self.folder_choices_ready,
            _ => true,
        };
        ControlState { visible, enabled }
    }

    /// Dynamic title overrides (e.g. folder status) remain optional so the
    /// presentation can fall back to the catalog title.
    pub fn title_override(&self, key: &str) -> Option<&'static str> {
        match key {
            "folder_list_status" => self.folder_status.title(),
            "folder_assignments" if self.folder_assignments_expanded => Some("hide_folder_assignments"),
            _ => None,
        }
    }

    pub fn summary_override(&self, key: &str) -> Option<&'static str> {
        match key {
            "send_client_info" if self.hide_mail_client => Some("account_identity_hidden"),
            "folder_list_status" if self.folder_status.retry_choices() || self.folder_status.retry_list() =>
                Some("message_list_retry"),
            _ => None,
        }
    }

    pub fn effective_send_client_info(&self) -> bool {
        self.send_client_info && !self.hide_mail_client
    }

    pub fn displayed_poll_minutes(&self, stored: i32) -> i32 {
        self.pending_poll_minutes.unwrap_or(stored)
    }
}
