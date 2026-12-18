//! Explicit public setting descriptions for the MCP adapter. Never enumerate
//! UI routes, storage defaults or account fields to infer exposure. Account
//! resolution, validation and commit authorization stay with the service.
//! "on" alone accepts the fixed true no-op; "fixed" rejects all writes.

use alloc::string::String;
use core::fmt::Write;

const GENERAL: &[(&str, &str)] = &[
    ("appCodeWarningMiB", "storage"),
    ("mailDatabasesWarningMiB", "storage"),
    ("attachmentCacheTargetMiB", "storage"),
    ("offlineMessageCacheTargetMiB", "storage"),
    ("otherCacheWarningMiB", "storage"),
    ("otherDataWarningMiB", "storage"),
    ("expiredPreviewCacheTargetMiB", "storage"),
    ("renderedMessageCacheSizeMiB", "storage"),
    ("remoteImageCacheSizeMiB", "images"),
    ("show_unified_inbox", "on"),
    ("messagelist_show_correspondent_names", "toggle"),
    ("messagelist_sender_above_subject", "toggle"),
    ("messagelist_show_contact_name", "toggle"),
    ("messagelist_show_contact_picture", "toggle"),
    ("messagelist_colorize_missing_contact_pictures", "on"),
    ("threaded_view", "toggle"),
    ("messageview_autofit_width", "toggle"),
    ("privacy_incognito_keyboard", "toggle"),
    ("message_list_subject_font", "choice:font_values"),
    ("message_list_sender_font", "choice:font_values"),
    ("message_list_date_font", "choice:font_values"),
    ("message_list_preview_font", "choice:font_values"),
    ("message_view_account_name_font", "choice:font_values"),
    ("message_view_sender_font", "choice:font_values"),
    ("message_view_recipients_font", "choice:font_values"),
    ("message_view_subject_font", "choice:font_values"),
    ("message_view_date_font", "choice:font_values"),
    ("message_compose_input_font", "choice:font_values"),
    ("message_view_content_font_slider", "integer:40:250"),
    ("confirm_actions", "confirm"),
    ("message_list_date_time_format", "choice:message_list_date_time_format_values"),
    ("theme", "choice:theme_values"),
    ("messagelist_preview_lines", "choice:preview_lines_values"),
    ("swipe_action_left", "choice:swipe_action_values"),
    ("swipe_action_right", "choice:swipe_action_values"),
    ("post_remove_navigation", "choice:post_remove_navigation_values"),
    ("post_mark_as_unread_navigation", "choice:post_mark_as_unread_navigation_values"),
];

const ACCOUNT: &[(&str, &str)] = &[
    ("mark_message_as_read_on_view", "on"),
    ("mark_message_as_read_on_delete", "fixed:BOOLEAN:markMessageAsReadOnDelete"),
    ("account_sync_remote_deletetions", "readonly"),
    ("always_show_cc_bcc", "fixed:BOOLEAN:alwaysShowCcBcc"),
    ("message_read_receipt", "fixed:BOOLEAN:messageReadReceipt"),
    ("default_quoted_text_shown", "fixed:BOOLEAN:defaultQuotedTextShown"),
    ("strip_signature", "fixed:BOOLEAN:stripSignature"),
    ("account_notify", "toggle"),
    ("account_notify_self", "toggle"),
    ("account_notify_contacts_mail_only", "fixed:BOOLEAN:notifyContactsMailOnly"),
    ("account_notify_sync", "fixed:BOOLEAN:notifyMailCheck"),
    ("openpgp_hide_sign_only", "toggle"),
    ("openpgp_encrypt_subject", "toggle"),
    ("openpgp_encrypt_all_drafts", "toggle"),
    ("autocrypt_prefer_encrypt", "toggle"),
    ("upload_sent_messages", "readonly"),
    ("ignore_chat_messages", "fixed:BOOLEAN:ignoreChatMessages"),
    ("subscribed_folders_only", "toggle"),
    ("account_hide_mail_client", "toggle"),
    ("account_hide_timezone", "toggle"),
    ("show_pictures_enum", "choice:show_pictures_values"),
    ("account_display_count", "fixed:CHOICE:displayCount"),
    ("account_message_age", "fixed:CHOICE:maximumPolledMessageAge"),
    ("account_autodownload_size", "fixed:CHOICE:maximumAutoDownloadMessageSize"),
    ("account_check_frequency", "choice:check_frequency_values"),
    ("delete_policy", "delete-name"),
    ("expunge_policy", "choice:expunge_policy_values"),
    ("max_push_folders", "view:push_limit_values"),
    ("idle_refresh_period", "fixed:CHOICE:idleRefreshMinutes"),
    ("message_format", "fixed:CHOICE:messageFormat"),
    ("quote_style", "choice:quote_style_values"),
    ("account_remote_search_num_results", "choice:remote_search_num_results_values"),
    ("chip_color", "integer:-2147483648:2147483647"),
    ("account_description", "text:256"),
    ("account_quote_prefix", "fixed:TEXT:quotePrefix"),
];

pub(super) fn write(out: &mut String, account: bool) -> core::fmt::Result {
    for (key, descriptor) in if account { ACCOUNT } else { GENERAL } {
        writeln!(out, "{key}\t{descriptor}")?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::collections::BTreeSet;

    #[test]
    fn explicit_scopes_do_not_expand_with_the_local_ui() {
        let general: BTreeSet<_> = GENERAL.iter().map(|row| row.0).collect();
        let account: BTreeSet<_> = ACCOUNT.iter().map(|row| row.0).collect();
        assert_eq!((general.len(), account.len()), (37, 35));
        assert!(general.is_disjoint(&account));
        for hidden in [
            "password", "openpgp_key", "account_combined_vibration", "account_ringtone",
            "send_client_info", "notification_light", "auto_select_folder", "oAuthState",
            "debug_logging", "sync_debug_logging", "messageview_visible_refile_actions",
        ] {
            assert!(!general.contains(hidden) && !account.contains(hidden));
        }
        assert!(ACCOUNT.contains(&("account_sync_remote_deletetions", "readonly")));
        assert!(ACCOUNT.contains(&("max_push_folders", "view:push_limit_values")));
        assert!(ACCOUNT.contains(&("mark_message_as_read_on_view", "on")));
        assert!(ACCOUNT.contains(&("mark_message_as_read_on_delete", "fixed:BOOLEAN:markMessageAsReadOnDelete")));
    }
}
