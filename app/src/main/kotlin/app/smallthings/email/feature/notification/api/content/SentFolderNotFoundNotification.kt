package app.smallthings.email.feature.notification.api.content

import app.smallthings.email.core.common.exception.rootCauseMessage
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.notification.api.NotificationChannel
import app.smallthings.email.feature.notification.api.NotificationGroup
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.icon.AuthenticationError
import app.smallthings.email.feature.notification.api.ui.icon.MailFetching
import app.smallthings.email.feature.notification.api.ui.icon.MailSendFailed
import app.smallthings.email.feature.notification.api.ui.icon.MailSending
import app.smallthings.email.feature.notification.api.ui.icon.NewMailSingleMail
import app.smallthings.email.feature.notification.api.ui.icon.NewMailSummaryMail
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcon
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcons
import app.smallthings.email.feature.notification.api.ui.style.InAppNotificationStyle
import app.smallthings.email.feature.notification.api.ui.style.NotificationPriority
import app.smallthings.email.feature.notification.api.ui.style.SystemNotificationStyle
import app.smallthings.email.feature.notification.api.ui.style.inAppNotificationStyle
import app.smallthings.email.feature.notification.api.ui.style.systemNotificationStyle
import app.smallthings.email.feature.notification.resources.api.Res
import app.smallthings.email.feature.notification.resources.api.getPluralString
import app.smallthings.email.feature.notification.resources.api.getString
import app.smallthings.email.feature.notification.resources.api.notification_additional_messages
import app.smallthings.email.feature.notification.resources.api.notification_authentication_error_title
import app.smallthings.email.feature.notification.resources.api.notification_authentication_incoming_server_error_text
import app.smallthings.email.feature.notification.resources.api.notification_authentication_outgoing_server_error_text
import app.smallthings.email.feature.notification.resources.api.notification_bg_send_ticker
import app.smallthings.email.feature.notification.resources.api.notification_bg_send_title
import app.smallthings.email.feature.notification.resources.api.notification_bg_sync_text
import app.smallthings.email.feature.notification.resources.api.notification_bg_sync_ticker
import app.smallthings.email.feature.notification.resources.api.notification_bg_sync_title
import app.smallthings.email.feature.notification.resources.api.notification_new_messages_title
import app.smallthings.email.feature.notification.resources.api.send_failure_subject
import app.smallthings.email.feature.notification.resources.api.sent_folder_not_found_title

/**
 * A notification that is displayed when the configured 'Sent' folder for an account is not configured.
 *
 * This typically happens when the folder was automatically detected or if it was manually changed to None by the user.
 *
 * The notification prompts the user to assign a new 'Sent' folder for the specified account.
 *
 * @property accountUuid The unique identifier of the account for which the 'Sent' folder is missing.
 * @property title The main title text of the notification, loaded from resources.
 */
@ConsistentCopyVisibility
data class SentFolderNotFoundNotification internal constructor(
    override val accountId: AccountId,
    override val title: String,
) : AppNotification(), InAppNotification {
    override val contentText: String = title
    override val severity: NotificationSeverity = NotificationSeverity.Warning
    override val icon: NotificationIcon get() = NotificationIcons.SentFolderNotFound
    override val actions: Set<NotificationAction> = setOf(NotificationAction.AssignSentFolder(accountId))
    override val inAppNotificationStyle: InAppNotificationStyle
        get() = inAppNotificationStyle { bannerGlobal(priority = NotificationPriority.Max) }
}


/**
 * Factory function to create a [SentFolderNotFoundNotification].
 *
 * @param accountId The [AccountId] of the account for which the 'Sent' folder is missing.
 * @return A new instance of [SentFolderNotFoundNotification] with the title loaded from string resources.
 */
suspend fun SentFolderNotFoundNotification(
    accountId: AccountId,
): SentFolderNotFoundNotification = SentFolderNotFoundNotification(
    accountId = accountId,
    title = getString(Res.string.sent_folder_not_found_title),
)

/**
 * Notification to be displayed when an authentication error occurs.
 *
 * This notification is both a [SystemNotification] and an [InAppNotification].
 */
@ConsistentCopyVisibility
data class AuthenticationErrorNotification private constructor(
    val isIncomingServerError: Boolean,
    override val accountId: AccountId,
    val accountNumber: Int,
    override val title: String,
    override val contentText: String?,
    override val channel: NotificationChannel,
) : AppNotification(), SystemNotification, InAppNotification {
    override val icon: NotificationIcon = NotificationIcons.AuthenticationError
    override val severity: NotificationSeverity = NotificationSeverity.Fatal
    override val actions: Set<NotificationAction> = buildSet {
        val action = if (isIncomingServerError) {
            NotificationAction.UpdateIncomingServerSettings(accountId, accountNumber)
        } else {
            NotificationAction.UpdateOutgoingServerSettings(accountId, accountNumber)
        }
        add(action)
        add(NotificationAction.Tap(override = action))
    }
    override val inAppNotificationStyle = inAppNotificationStyle { bannerInline() }

    override fun asLockscreenNotification(): SystemNotification.LockscreenNotification =
        SystemNotification.LockscreenNotification(
            notification = copy(contentText = null),
        )

    companion object {
        /**
         * Creates an [AuthenticationErrorNotification].
         *
         * @param accountId The [AccountId]] of the account associated with the authentication error.
         * @param accountDisplayName The display name of the account associated with the authentication error.
         * @return An [AuthenticationErrorNotification] instance.
         */
        suspend operator fun invoke(
            accountId: AccountId,
            accountDisplayName: String,
            accountNumber: Int,
            isIncomingServerError: Boolean,
        ): AuthenticationErrorNotification = AuthenticationErrorNotification(
            isIncomingServerError = isIncomingServerError,
            accountId = accountId,
            accountNumber = accountNumber,
            title = getString(resource = Res.string.notification_authentication_error_title),
            contentText = getString(
                resource = if (isIncomingServerError) {
                    Res.string.notification_authentication_incoming_server_error_text
                } else {
                    Res.string.notification_authentication_outgoing_server_error_text
                },
                accountDisplayName,
            ),
            channel = NotificationChannel.Miscellaneous(accountId = accountId),
        )
    }
}

/**
 * Represents mail-related notifications. By default, all mail-related subclasses are [SystemNotification],
 * however they may also implement [InAppNotification] for more severe notifications.
 */
sealed class MailNotification : AppNotification(), SystemNotification {
    override val severity: NotificationSeverity = NotificationSeverity.Information

    data class Fetching(
        override val accountId: AccountId,
        override val title: String,
        override val accessibilityText: String,
        override val contentText: String?,
        override val channel: NotificationChannel,
        override val icon: NotificationIcon = NotificationIcons.MailFetching,
    ) : MailNotification() {
        override fun asLockscreenNotification(): SystemNotification.LockscreenNotification =
            SystemNotification.LockscreenNotification(
                notification = copy(contentText = null, accessibilityText = title),
            )

        companion object {
            /**
             * Creates a [Fetching] notification.
             *
             * @param accountId The [AccountId] of the account being fetched.
             * @param accountDisplayName The display name of the account being fetched.
             * @param folderName The name of the folder being fetched, or null if fetching all folders.
             * @return A [Fetching] notification.
             */
            suspend operator fun invoke(
                accountId: AccountId,
                accountDisplayName: String,
                folderName: String?,
            ): Fetching {
                val title = getString(resource = Res.string.notification_bg_sync_title)
                return Fetching(
                    accountId = accountId,
                    title = title,
                    accessibilityText = folderName?.let { folderName ->
                        getString(
                            resource = Res.string.notification_bg_sync_ticker,
                            accountDisplayName,
                            folderName,
                        )
                    } ?: title,
                    contentText = folderName?.let { folderName ->
                        getString(
                            resource = Res.string.notification_bg_sync_text,
                            accountDisplayName,
                            folderName,
                        )
                    } ?: accountDisplayName,
                    channel = NotificationChannel.Miscellaneous(accountId = accountId),
                )
            }
        }
    }

    data class Sending(
        override val accountId: AccountId,
        override val title: String,
        override val accessibilityText: String,
        override val contentText: String?,
        override val channel: NotificationChannel,
        override val icon: NotificationIcon = NotificationIcons.MailSending,
    ) : MailNotification() {
        override fun asLockscreenNotification(): SystemNotification.LockscreenNotification =
            SystemNotification.LockscreenNotification(
                notification = copy(contentText = null, accessibilityText = title),
            )

        companion object {
            /**
             * Creates a [Sending] notification.
             *
             * @param accountId The [AccountId] of the account sending the message.
             * @param accountDisplayName The display name of the account sending the message.
             * @return A [Sending] notification.
             */
            suspend operator fun invoke(
                accountId: AccountId,
                accountDisplayName: String,
            ): Sending = Sending(
                accountId = accountId,
                title = getString(resource = Res.string.notification_bg_send_title),
                accessibilityText = getString(
                    resource = Res.string.notification_bg_send_ticker,
                    accountDisplayName,
                ),
                contentText = accountDisplayName,
                channel = NotificationChannel.Miscellaneous(accountId = accountId),
            )
        }
    }

    data class SendFailed(
        override val accountId: AccountId,
        override val title: String,
        override val contentText: String?,
        override val channel: NotificationChannel,
        override val icon: NotificationIcon = NotificationIcons.MailSendFailed,
    ) : MailNotification(), InAppNotification {
        override val severity: NotificationSeverity = NotificationSeverity.Critical
        override fun asLockscreenNotification(): SystemNotification.LockscreenNotification =
            SystemNotification.LockscreenNotification(
                notification = copy(contentText = null),
            )

        override val actions: Set<NotificationAction> = setOf(NotificationAction.Retry)

        companion object {
            /**
             * Creates a [SendFailed] notification.
             *
             * @param accountId The [AccountId] of the account sending the message.
             * @param exception The exception that occurred during sending.
             * @return A [SendFailed] notification.
             */
            suspend operator fun invoke(
                accountId: AccountId,
                exception: Exception,
            ): SendFailed = SendFailed(
                accountId = accountId,
                title = getString(resource = Res.string.send_failure_subject),
                contentText = exception.rootCauseMessage,
                channel = NotificationChannel.Miscellaneous(accountId = accountId),
            )
        }
    }

    /**
     * Represents a notification for a single new email.
     *
     * @property accountId The [AccountId] of the account that received the email.
     * @property accountName The display name of the account that received the email.
     * @property messagesNotificationChannelSuffix The suffix for the messages notification channel.
     * @property summary A short summary of the email content.
     * @property sender The sender of the email.
     * @property subject The subject of the email.
     * @property preview A preview of the email content.
     * @property group The notification group this notification belongs to, if any.
     */
    data class NewMailSingleMail(
        override val accountId: AccountId,
        val accountName: String,
        val messagesNotificationChannelSuffix: String,
        val summary: String,
        val sender: String,
        val subject: String,
        val preview: String,
        override val group: NotificationGroup?,
        override val icon: NotificationIcon = NotificationIcons.NewMailSingleMail,
    ) : MailNotification() {
        override val title: String = sender
        override val contentText: String = subject

        override val channel: NotificationChannel = NotificationChannel.Messages(
            accountId = accountId,
            suffix = messagesNotificationChannelSuffix,
        )

        override val actions: Set<NotificationAction> = setOf(
            NotificationAction.Reply,
            NotificationAction.MarkAsRead,
            NotificationAction.Delete,
            NotificationAction.Archive,
            NotificationAction.MarkAsSpam,
        )
        override val systemNotificationStyle: SystemNotificationStyle = systemNotificationStyle {
            bigText(preview)
        }
    }

    /**
     * Represents a summary notification for new mail.
     *
     * @property accountUuid The UUID of the account.
     * @property accountName The display name of the account.
     * @property messagesNotificationChannelSuffix The suffix for the messages notification channel.
     * @property title The title of the notification.
     * @property contentText The content text of the notification, or null if there is no content text.
     * @property group The notification group this summary belongs to.
     */
    @ConsistentCopyVisibility
    data class NewMailSummaryMail private constructor(
        override val accountId: AccountId,
        val accountName: String,
        val newMessageCount: Int,
        val messagesNotificationChannelSuffix: String,
        override val title: String,
        override val contentText: String?,
        override val group: NotificationGroup,
        override val icon: NotificationIcon = NotificationIcons.NewMailSummaryMail,
    ) : MailNotification() {
        override val channel: NotificationChannel = NotificationChannel.Messages(
            accountId = accountId,
            suffix = messagesNotificationChannelSuffix,
        )

        override val actions: Set<NotificationAction> = setOf(
            NotificationAction.Reply,
            NotificationAction.MarkAsRead,
            NotificationAction.Delete,
            NotificationAction.Archive,
            NotificationAction.MarkAsSpam,
        )

        companion object {
            /**
             * Creates a [NewMailSummaryMail] notification.
             *
             * @param accountId The [AccountId] of the account.
             * @param accountDisplayName The display name of the account.
             * @param messagesNotificationChannelSuffix The suffix for the messages notification channel.
             * @param newMessageCount The number of new messages.
             * @param additionalMessagesCount The number of additional messages (not shown in individual
             * notifications).
             * @param group The notification group this summary belongs to.
             * @return A [NewMailSummaryMail] notification.
             */
            suspend operator fun invoke(
                accountId: AccountId,
                accountDisplayName: String,
                messagesNotificationChannelSuffix: String,
                newMessageCount: Int,
                additionalMessagesCount: Int,
                group: NotificationGroup,
            ): NewMailSummaryMail = NewMailSummaryMail(
                accountId = accountId,
                accountName = accountDisplayName,
                newMessageCount = newMessageCount,
                messagesNotificationChannelSuffix = messagesNotificationChannelSuffix,
                title = getPluralString(
                    Res.plurals.notification_new_messages_title,
                    newMessageCount,
                    newMessageCount,
                ),
                contentText = if (additionalMessagesCount > 0) {
                    getString(
                        Res.string.notification_additional_messages,
                        additionalMessagesCount,
                        accountDisplayName,
                    )
                } else {
                    accountDisplayName
                },
                group = group,
            )
        }
    }
}
