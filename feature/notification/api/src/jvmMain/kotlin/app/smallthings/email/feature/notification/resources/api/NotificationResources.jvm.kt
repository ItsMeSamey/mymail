package app.smallthings.email.feature.notification.resources.api

import java.util.Locale

/** The non-Android target is used by command-line tools and host-side tests. */
actual suspend fun getString(resource: StringResource, vararg formatArgs: Any): String {
    val value = when (resource.key) {
        "notification_channel_push_title" -> "Synchronize (Push)"
        "notification_channel_push_description" -> "Displayed while waiting for new messages"
        "notification_channel_messages_title" -> "Messages"
        "notification_channel_messages_description" -> "Notifications related to messages"
        "notification_channel_miscellaneous_title" -> "Miscellaneous"
        "notification_channel_miscellaneous_description" -> "Miscellaneous notifications like errors etc."
        "notification_notify_error_title" -> "Notification error"
        "notification_notify_error_text" -> "An error has occurred while trying to create a system notification for a new message. The reason is most likely a missing notification sound.\n\nTap to open notification settings."
        "notification_authentication_error_title" -> "Authentication failed"
        "notification_authentication_incoming_server_error_text" -> "Authentication failed for %1\$s. Update your incoming server settings."
        "notification_authentication_outgoing_server_error_text" -> "Authentication failed for %1\$s. Update your outgoing server settings."
        "notification_certificate_error_public" -> "Certificate error"
        "notification_certificate_error_title" -> "Certificate error for %1\$s"
        "notification_certificate_error_text" -> "Check your server settings"
        "notification_bg_sync_ticker" -> "Checking mail: %1\$s: %2\$s"
        "notification_bg_sync_title" -> "Checking mail"
        "notification_bg_sync_text" -> "%1\$s: %2\$s"
        "notification_bg_send_ticker" -> "Sending mail: %1\$s"
        "notification_bg_send_title" -> "Sending mail"
        "send_failure_subject" -> "Failed to send some messages"
        "notification_additional_messages" -> "+ %1\$d more on %2\$s"
        "push_notification_state_initializing" -> "Initializing…"
        "push_notification_state_listening" -> "Waiting for new emails"
        "push_notification_state_wait_background_sync" -> "Sleeping until background sync is allowed"
        "push_notification_state_wait_network" -> "Sleeping until network is available"
        "push_notification_state_alarm_permission_missing" -> "Missing permission to schedule alarms"
        "push_notification_info" -> "Tap to learn more."
        "push_notification_grant_alarm_permission" -> "Tap to grant permission."
        "push_info_disable_push_action" -> "Disable Push"
        "notification_action_reply" -> "Reply"
        "notification_action_mark_as_read" -> "Mark Read"
        "notification_action_mark_all_as_read" -> "Mark All Read"
        "notification_action_delete" -> "Delete"
        "notification_action_delete_all" -> "Delete All"
        "notification_action_archive" -> "Archive"
        "notification_action_archive_all" -> "Archive All"
        "notification_action_spam" -> "Spam"
        "notification_action_retry" -> "Retry"
        "notification_action_update_server_settings" -> "Update Server Settings"
        "notification_action_assign_sent_folder" -> "Assign folder"
        "banner_inline_notification_check_error_notifications" -> "Check Error Notifications"
        "banner_inline_notification_some_messages_need_attention" -> "Some messages need your attention."
        "banner_inline_notification_open_notifications" -> "Open notifications"
        "banner_inline_notification_learn_more" -> "Learn more"
        "banner_inline_notification_view_support_article" -> "View support article"
        "sent_folder_not_found_title" -> "Sent folder not available."
        else -> error("Unknown notification string resource: ${resource.key}")
    }
    return if (formatArgs.isEmpty()) value else String.format(Locale.ENGLISH, value, *formatArgs)
}

actual suspend fun getPluralString(
    resource: PluralStringResource,
    quantity: Int,
    vararg formatArgs: Any,
): String {
    val value = when (resource.key) {
        "notification_new_messages_title" -> if (quantity == 1) "%1\$d new message" else "%1\$d new messages"
        else -> error("Unknown notification plural resource: ${resource.key}")
    }
    return if (formatArgs.isEmpty()) value else String.format(Locale.ENGLISH, value, *formatArgs)
}
