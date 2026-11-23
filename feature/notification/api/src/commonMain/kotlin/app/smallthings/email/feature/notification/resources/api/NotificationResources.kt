package app.smallthings.email.feature.notification.resources.api

/** A platform-independent reference to an Android string resource. */
data class StringResource internal constructor(val key: String)

/** A platform-independent reference to an Android quantity string resource. */
data class PluralStringResource internal constructor(val key: String)

object Res {
    object string
    object plurals
}

expect suspend fun getString(resource: StringResource, vararg formatArgs: Any): String

expect suspend fun getPluralString(
    resource: PluralStringResource,
    quantity: Int,
    vararg formatArgs: Any,
): String

private val notification_channel_push_titleResource = StringResource("notification_channel_push_title")
val Res.string.notification_channel_push_title: StringResource get() = notification_channel_push_titleResource
private val notification_channel_push_descriptionResource = StringResource("notification_channel_push_description")
val Res.string.notification_channel_push_description: StringResource get() = notification_channel_push_descriptionResource
private val notification_channel_messages_titleResource = StringResource("notification_channel_messages_title")
val Res.string.notification_channel_messages_title: StringResource get() = notification_channel_messages_titleResource
private val notification_channel_messages_descriptionResource = StringResource("notification_channel_messages_description")
val Res.string.notification_channel_messages_description: StringResource get() = notification_channel_messages_descriptionResource
private val notification_channel_miscellaneous_titleResource = StringResource("notification_channel_miscellaneous_title")
val Res.string.notification_channel_miscellaneous_title: StringResource get() = notification_channel_miscellaneous_titleResource
private val notification_channel_miscellaneous_descriptionResource = StringResource("notification_channel_miscellaneous_description")
val Res.string.notification_channel_miscellaneous_description: StringResource get() = notification_channel_miscellaneous_descriptionResource
private val notification_notify_error_titleResource = StringResource("notification_notify_error_title")
val Res.string.notification_notify_error_title: StringResource get() = notification_notify_error_titleResource
private val notification_notify_error_textResource = StringResource("notification_notify_error_text")
val Res.string.notification_notify_error_text: StringResource get() = notification_notify_error_textResource
private val notification_authentication_error_titleResource = StringResource("notification_authentication_error_title")
val Res.string.notification_authentication_error_title: StringResource get() = notification_authentication_error_titleResource
private val notification_authentication_incoming_server_error_textResource = StringResource("notification_authentication_incoming_server_error_text")
val Res.string.notification_authentication_incoming_server_error_text: StringResource get() = notification_authentication_incoming_server_error_textResource
private val notification_authentication_outgoing_server_error_textResource = StringResource("notification_authentication_outgoing_server_error_text")
val Res.string.notification_authentication_outgoing_server_error_text: StringResource get() = notification_authentication_outgoing_server_error_textResource
private val notification_certificate_error_publicResource = StringResource("notification_certificate_error_public")
val Res.string.notification_certificate_error_public: StringResource get() = notification_certificate_error_publicResource
private val notification_certificate_error_titleResource = StringResource("notification_certificate_error_title")
val Res.string.notification_certificate_error_title: StringResource get() = notification_certificate_error_titleResource
private val notification_certificate_error_textResource = StringResource("notification_certificate_error_text")
val Res.string.notification_certificate_error_text: StringResource get() = notification_certificate_error_textResource
private val notification_bg_sync_tickerResource = StringResource("notification_bg_sync_ticker")
val Res.string.notification_bg_sync_ticker: StringResource get() = notification_bg_sync_tickerResource
private val notification_bg_sync_titleResource = StringResource("notification_bg_sync_title")
val Res.string.notification_bg_sync_title: StringResource get() = notification_bg_sync_titleResource
private val notification_bg_sync_textResource = StringResource("notification_bg_sync_text")
val Res.string.notification_bg_sync_text: StringResource get() = notification_bg_sync_textResource
private val notification_bg_send_tickerResource = StringResource("notification_bg_send_ticker")
val Res.string.notification_bg_send_ticker: StringResource get() = notification_bg_send_tickerResource
private val notification_bg_send_titleResource = StringResource("notification_bg_send_title")
val Res.string.notification_bg_send_title: StringResource get() = notification_bg_send_titleResource
private val send_failure_subjectResource = StringResource("send_failure_subject")
val Res.string.send_failure_subject: StringResource get() = send_failure_subjectResource
private val notification_additional_messagesResource = StringResource("notification_additional_messages")
val Res.string.notification_additional_messages: StringResource get() = notification_additional_messagesResource
private val push_notification_state_initializingResource = StringResource("push_notification_state_initializing")
val Res.string.push_notification_state_initializing: StringResource get() = push_notification_state_initializingResource
private val push_notification_state_listeningResource = StringResource("push_notification_state_listening")
val Res.string.push_notification_state_listening: StringResource get() = push_notification_state_listeningResource
private val push_notification_state_wait_background_syncResource = StringResource("push_notification_state_wait_background_sync")
val Res.string.push_notification_state_wait_background_sync: StringResource get() = push_notification_state_wait_background_syncResource
private val push_notification_state_wait_networkResource = StringResource("push_notification_state_wait_network")
val Res.string.push_notification_state_wait_network: StringResource get() = push_notification_state_wait_networkResource
private val push_notification_state_alarm_permission_missingResource = StringResource("push_notification_state_alarm_permission_missing")
val Res.string.push_notification_state_alarm_permission_missing: StringResource get() = push_notification_state_alarm_permission_missingResource
private val push_notification_infoResource = StringResource("push_notification_info")
val Res.string.push_notification_info: StringResource get() = push_notification_infoResource
private val push_notification_grant_alarm_permissionResource = StringResource("push_notification_grant_alarm_permission")
val Res.string.push_notification_grant_alarm_permission: StringResource get() = push_notification_grant_alarm_permissionResource
private val push_info_disable_push_actionResource = StringResource("push_info_disable_push_action")
val Res.string.push_info_disable_push_action: StringResource get() = push_info_disable_push_actionResource
private val notification_action_replyResource = StringResource("notification_action_reply")
val Res.string.notification_action_reply: StringResource get() = notification_action_replyResource
private val notification_action_mark_as_readResource = StringResource("notification_action_mark_as_read")
val Res.string.notification_action_mark_as_read: StringResource get() = notification_action_mark_as_readResource
private val notification_action_mark_all_as_readResource = StringResource("notification_action_mark_all_as_read")
val Res.string.notification_action_mark_all_as_read: StringResource get() = notification_action_mark_all_as_readResource
private val notification_action_deleteResource = StringResource("notification_action_delete")
val Res.string.notification_action_delete: StringResource get() = notification_action_deleteResource
private val notification_action_delete_allResource = StringResource("notification_action_delete_all")
val Res.string.notification_action_delete_all: StringResource get() = notification_action_delete_allResource
private val notification_action_archiveResource = StringResource("notification_action_archive")
val Res.string.notification_action_archive: StringResource get() = notification_action_archiveResource
private val notification_action_archive_allResource = StringResource("notification_action_archive_all")
val Res.string.notification_action_archive_all: StringResource get() = notification_action_archive_allResource
private val notification_action_spamResource = StringResource("notification_action_spam")
val Res.string.notification_action_spam: StringResource get() = notification_action_spamResource
private val notification_action_retryResource = StringResource("notification_action_retry")
val Res.string.notification_action_retry: StringResource get() = notification_action_retryResource
private val notification_action_update_server_settingsResource = StringResource("notification_action_update_server_settings")
val Res.string.notification_action_update_server_settings: StringResource get() = notification_action_update_server_settingsResource
private val notification_action_assign_sent_folderResource = StringResource("notification_action_assign_sent_folder")
val Res.string.notification_action_assign_sent_folder: StringResource get() = notification_action_assign_sent_folderResource
private val banner_inline_notification_check_error_notificationsResource = StringResource("banner_inline_notification_check_error_notifications")
val Res.string.banner_inline_notification_check_error_notifications: StringResource get() = banner_inline_notification_check_error_notificationsResource
private val banner_inline_notification_some_messages_need_attentionResource = StringResource("banner_inline_notification_some_messages_need_attention")
val Res.string.banner_inline_notification_some_messages_need_attention: StringResource get() = banner_inline_notification_some_messages_need_attentionResource
private val banner_inline_notification_open_notificationsResource = StringResource("banner_inline_notification_open_notifications")
val Res.string.banner_inline_notification_open_notifications: StringResource get() = banner_inline_notification_open_notificationsResource
private val banner_inline_notification_learn_moreResource = StringResource("banner_inline_notification_learn_more")
val Res.string.banner_inline_notification_learn_more: StringResource get() = banner_inline_notification_learn_moreResource
private val banner_inline_notification_view_support_articleResource = StringResource("banner_inline_notification_view_support_article")
val Res.string.banner_inline_notification_view_support_article: StringResource get() = banner_inline_notification_view_support_articleResource
private val sent_folder_not_found_titleResource = StringResource("sent_folder_not_found_title")
val Res.string.sent_folder_not_found_title: StringResource get() = sent_folder_not_found_titleResource
private val notification_new_messages_titleResource = PluralStringResource("notification_new_messages_title")
val Res.plurals.notification_new_messages_title: PluralStringResource get() = notification_new_messages_titleResource
