package app.smallthings.email.feature.notification.resources.api

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import app.smallthings.email.android.R

@JvmInline
value class StringResource internal constructor(@get:StringRes internal val id: Int)

@JvmInline
value class PluralStringResource internal constructor(@get:PluralsRes internal val id: Int)

object Res {
    object string
    object plurals
}

val Res.string.notification_channel_push_title: StringResource
    get() = StringResource(R.string.notification_channel_push_title)

val Res.string.notification_channel_push_description: StringResource
    get() = StringResource(R.string.notification_channel_push_description)

val Res.string.notification_channel_messages_title: StringResource
    get() = StringResource(R.string.email_notification_notification_channel_messages_title)

val Res.string.notification_channel_messages_description: StringResource
    get() = StringResource(R.string.notification_channel_messages_description)

val Res.string.notification_channel_miscellaneous_title: StringResource
    get() = StringResource(R.string.email_notification_notification_channel_miscellaneous_title)

val Res.string.notification_channel_miscellaneous_description: StringResource
    get() = StringResource(R.string.notification_channel_miscellaneous_description)

val Res.string.notification_notify_error_title: StringResource
    get() = StringResource(R.string.notification_notify_error_title)

val Res.string.notification_notify_error_text: StringResource
    get() = StringResource(R.string.notification_notify_error_text)

val Res.string.notification_authentication_error_title: StringResource
    get() = StringResource(R.string.email_notification_notification_authentication_error_title)

val Res.string.notification_authentication_incoming_server_error_text: StringResource
    get() = StringResource(R.string.email_notification_notification_authentication_incoming_server_error_text)

val Res.string.notification_authentication_outgoing_server_error_text: StringResource
    get() = StringResource(R.string.email_notification_notification_authentication_outgoing_server_error_text)

val Res.string.notification_certificate_error_public: StringResource
    get() = StringResource(R.string.notification_certificate_error_public)

val Res.string.notification_certificate_error_title: StringResource
    get() = StringResource(R.string.email_notification_notification_certificate_error_title)

val Res.string.notification_certificate_error_text: StringResource
    get() = StringResource(R.string.email_notification_notification_certificate_error_text)

val Res.string.notification_bg_sync_ticker: StringResource
    get() = StringResource(R.string.email_notification_notification_bg_sync_ticker)

val Res.string.notification_bg_sync_title: StringResource
    get() = StringResource(R.string.email_notification_notification_bg_sync_title)

val Res.string.notification_bg_sync_text: StringResource
    get() = StringResource(R.string.email_notification_notification_bg_sync_text)

val Res.string.notification_bg_send_ticker: StringResource
    get() = StringResource(R.string.email_notification_notification_bg_send_ticker)

val Res.string.notification_bg_send_title: StringResource
    get() = StringResource(R.string.email_notification_notification_bg_send_title)

val Res.string.send_failure_subject: StringResource
    get() = StringResource(R.string.send_failure_subject)

val Res.string.notification_additional_messages: StringResource
    get() = StringResource(R.string.email_notification_notification_additional_messages)

val Res.string.push_notification_state_initializing: StringResource
    get() = StringResource(R.string.push_notification_state_initializing)

val Res.string.push_notification_state_listening: StringResource
    get() = StringResource(R.string.email_notification_push_notification_state_listening)

val Res.string.push_notification_state_wait_background_sync: StringResource
    get() = StringResource(R.string.push_notification_state_wait_background_sync)

val Res.string.push_notification_state_wait_network: StringResource
    get() = StringResource(R.string.push_notification_state_wait_network)

val Res.string.push_notification_state_alarm_permission_missing: StringResource
    get() = StringResource(R.string.email_notification_push_notification_state_alarm_permission_missing)

val Res.string.push_notification_info: StringResource
    get() = StringResource(R.string.email_notification_push_notification_info)

val Res.string.push_notification_grant_alarm_permission: StringResource
    get() = StringResource(R.string.push_notification_grant_alarm_permission)

val Res.string.push_info_disable_push_action: StringResource
    get() = StringResource(R.string.email_notification_push_info_disable_push_action)

val Res.string.notification_action_reply: StringResource
    get() = StringResource(R.string.email_notification_notification_action_reply)

val Res.string.notification_action_mark_as_read: StringResource
    get() = StringResource(R.string.notification_action_mark_as_read)

val Res.string.notification_action_mark_all_as_read: StringResource
    get() = StringResource(R.string.notification_action_mark_all_as_read)

val Res.string.notification_action_delete: StringResource
    get() = StringResource(R.string.email_notification_notification_action_delete)

val Res.string.notification_action_delete_all: StringResource
    get() = StringResource(R.string.email_notification_notification_action_delete_all)

val Res.string.notification_action_archive: StringResource
    get() = StringResource(R.string.email_notification_notification_action_archive)

val Res.string.notification_action_archive_all: StringResource
    get() = StringResource(R.string.notification_action_archive_all)

val Res.string.notification_action_spam: StringResource
    get() = StringResource(R.string.email_notification_notification_action_spam)

val Res.string.notification_action_retry: StringResource
    get() = StringResource(R.string.email_notification_notification_action_retry)

val Res.string.notification_action_update_server_settings: StringResource
    get() = StringResource(R.string.email_notification_notification_action_update_server_settings)

val Res.string.notification_action_assign_sent_folder: StringResource
    get() = StringResource(R.string.email_notification_notification_action_assign_sent_folder)

val Res.string.banner_inline_notification_check_error_notifications: StringResource
    get() = StringResource(R.string.email_notification_banner_inline_notification_check_error_notifications)

val Res.string.banner_inline_notification_some_messages_need_attention: StringResource
    get() = StringResource(R.string.email_notification_banner_inline_notification_some_messages_need_attention)

val Res.string.banner_inline_notification_open_notifications: StringResource
    get() = StringResource(R.string.email_notification_banner_inline_notification_open_notifications)

val Res.string.banner_inline_notification_learn_more: StringResource
    get() = StringResource(R.string.email_notification_banner_inline_notification_learn_more)

val Res.string.banner_inline_notification_view_support_article: StringResource
    get() = StringResource(R.string.email_notification_banner_inline_notification_view_support_article)

val Res.string.sent_folder_not_found_title: StringResource
    get() = StringResource(R.string.email_notification_sent_folder_not_found_title)

val Res.plurals.notification_new_messages_title: PluralStringResource
    get() = PluralStringResource(R.plurals.email_notification_notification_new_messages_title)
