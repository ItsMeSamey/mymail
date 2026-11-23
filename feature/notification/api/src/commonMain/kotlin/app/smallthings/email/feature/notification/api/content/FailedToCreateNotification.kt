package app.smallthings.email.feature.notification.api.content

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.notification.api.NotificationChannel
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.ui.icon.FailedToCreate
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcon
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcons
import app.smallthings.email.feature.notification.resources.api.Res
import app.smallthings.email.feature.notification.resources.api.notification_notify_error_text
import app.smallthings.email.feature.notification.resources.api.notification_notify_error_title
import app.smallthings.email.feature.notification.resources.api.getString

/**
 * Represents a notification indicating that the creation of another notification has failed.
 *
 * This notification is displayed both as a system notification and an in-app notification.
 * It has a critical severity level.
 */
@ConsistentCopyVisibility
data class FailedToCreateNotification private constructor(
    override val accountId: AccountId,
    override val title: String,
    override val contentText: String?,
    override val channel: NotificationChannel,
    val failedNotification: AppNotification,
    override val icon: NotificationIcon = NotificationIcons.FailedToCreate,
) : AppNotification(), SystemNotification, InAppNotification {
    override val severity: NotificationSeverity = NotificationSeverity.Critical

    companion object {
        /**
         * Creates a [FailedToCreateNotification] instance.
         *
         * @param accountId The [AccountId] of the account associated with the failed notification.
         * @param failedNotification The original [AppNotification] that failed to be created.
         * @return A [FailedToCreateNotification] instance.
         */
        suspend operator fun invoke(
            accountId: AccountId,
            failedNotification: AppNotification,
        ): FailedToCreateNotification = FailedToCreateNotification(
            accountId = accountId,
            title = getString(resource = Res.string.notification_notify_error_title),
            contentText = getString(resource = Res.string.notification_notify_error_text),
            channel = NotificationChannel.Miscellaneous(accountId = accountId),
            failedNotification = failedNotification,
        )
    }
}
