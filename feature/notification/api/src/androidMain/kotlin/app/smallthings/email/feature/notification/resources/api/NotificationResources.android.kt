package app.smallthings.email.feature.notification.resources.api

import android.content.Context
import app.smallthings.email.feature.notification.api.R
import org.koin.core.context.GlobalContext

actual suspend fun getString(resource: StringResource, vararg formatArgs: Any): String =
    GlobalContext.get().get<Context>().notificationString(resource, *formatArgs)

actual suspend fun getPluralString(
    resource: PluralStringResource,
    quantity: Int,
    vararg formatArgs: Any,
): String = GlobalContext.get().get<Context>().notificationPluralString(resource, quantity, *formatArgs)

/** Resolve using this context so an Activity's selected locale is respected. */
fun Context.notificationString(resource: StringResource, vararg formatArgs: Any): String =
    if (formatArgs.isEmpty()) getString(resource.androidResourceId())
    else getString(resource.androidResourceId(), *formatArgs)

fun Context.notificationPluralString(
    resource: PluralStringResource,
    quantity: Int,
    vararg formatArgs: Any,
): String = if (formatArgs.isEmpty()) resources.getQuantityString(resource.androidResourceId(), quantity)
else resources.getQuantityString(resource.androidResourceId(), quantity, *formatArgs)

private fun StringResource.androidResourceId(): Int = when (key) {
    "notification_channel_push_title" -> R.string.email_notification_notification_channel_push_title
    "notification_channel_push_description" -> R.string.email_notification_notification_channel_push_description
    "notification_channel_messages_title" -> R.string.email_notification_notification_channel_messages_title
    "notification_channel_messages_description" -> R.string.email_notification_notification_channel_messages_description
    "notification_channel_miscellaneous_title" -> R.string.email_notification_notification_channel_miscellaneous_title
    "notification_channel_miscellaneous_description" -> R.string.email_notification_notification_channel_miscellaneous_description
    "notification_notify_error_title" -> R.string.email_notification_notification_notify_error_title
    "notification_notify_error_text" -> R.string.email_notification_notification_notify_error_text
    "notification_authentication_error_title" -> R.string.email_notification_notification_authentication_error_title
    "notification_authentication_incoming_server_error_text" -> R.string.email_notification_notification_authentication_incoming_server_error_text
    "notification_authentication_outgoing_server_error_text" -> R.string.email_notification_notification_authentication_outgoing_server_error_text
    "notification_certificate_error_public" -> R.string.email_notification_notification_certificate_error_public
    "notification_certificate_error_title" -> R.string.email_notification_notification_certificate_error_title
    "notification_certificate_error_text" -> R.string.email_notification_notification_certificate_error_text
    "notification_bg_sync_ticker" -> R.string.email_notification_notification_bg_sync_ticker
    "notification_bg_sync_title" -> R.string.email_notification_notification_bg_sync_title
    "notification_bg_sync_text" -> R.string.email_notification_notification_bg_sync_text
    "notification_bg_send_ticker" -> R.string.email_notification_notification_bg_send_ticker
    "notification_bg_send_title" -> R.string.email_notification_notification_bg_send_title
    "send_failure_subject" -> R.string.email_notification_send_failure_subject
    "notification_additional_messages" -> R.string.email_notification_notification_additional_messages
    "push_notification_state_initializing" -> R.string.email_notification_push_notification_state_initializing
    "push_notification_state_listening" -> R.string.email_notification_push_notification_state_listening
    "push_notification_state_wait_background_sync" -> R.string.email_notification_push_notification_state_wait_background_sync
    "push_notification_state_wait_network" -> R.string.email_notification_push_notification_state_wait_network
    "push_notification_state_alarm_permission_missing" -> R.string.email_notification_push_notification_state_alarm_permission_missing
    "push_notification_info" -> R.string.email_notification_push_notification_info
    "push_notification_grant_alarm_permission" -> R.string.email_notification_push_notification_grant_alarm_permission
    "push_info_disable_push_action" -> R.string.email_notification_push_info_disable_push_action
    "notification_action_reply" -> R.string.email_notification_notification_action_reply
    "notification_action_mark_as_read" -> R.string.email_notification_notification_action_mark_as_read
    "notification_action_mark_all_as_read" -> R.string.email_notification_notification_action_mark_all_as_read
    "notification_action_delete" -> R.string.email_notification_notification_action_delete
    "notification_action_delete_all" -> R.string.email_notification_notification_action_delete_all
    "notification_action_archive" -> R.string.email_notification_notification_action_archive
    "notification_action_archive_all" -> R.string.email_notification_notification_action_archive_all
    "notification_action_spam" -> R.string.email_notification_notification_action_spam
    "notification_action_retry" -> R.string.email_notification_notification_action_retry
    "notification_action_update_server_settings" -> R.string.email_notification_notification_action_update_server_settings
    "notification_action_assign_sent_folder" -> R.string.email_notification_notification_action_assign_sent_folder
    "banner_inline_notification_check_error_notifications" -> R.string.email_notification_banner_inline_notification_check_error_notifications
    "banner_inline_notification_some_messages_need_attention" -> R.string.email_notification_banner_inline_notification_some_messages_need_attention
    "banner_inline_notification_open_notifications" -> R.string.email_notification_banner_inline_notification_open_notifications
    "banner_inline_notification_learn_more" -> R.string.email_notification_banner_inline_notification_learn_more
    "banner_inline_notification_view_support_article" -> R.string.email_notification_banner_inline_notification_view_support_article
    "sent_folder_not_found_title" -> R.string.email_notification_sent_folder_not_found_title
    else -> error("Unknown notification string resource: $key")
}

private fun PluralStringResource.androidResourceId(): Int = when (key) {
    "notification_new_messages_title" -> R.plurals.email_notification_notification_new_messages_title
    else -> error("Unknown notification plural resource: $key")
}
