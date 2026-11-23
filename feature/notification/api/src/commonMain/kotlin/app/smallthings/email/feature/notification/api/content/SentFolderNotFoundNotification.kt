package app.smallthings.email.feature.notification.api.content

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcon
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcons
import app.smallthings.email.feature.notification.api.ui.style.InAppNotificationStyle
import app.smallthings.email.feature.notification.api.ui.style.NotificationPriority
import app.smallthings.email.feature.notification.api.ui.style.inAppNotificationStyle
import app.smallthings.email.feature.notification.resources.api.Res
import app.smallthings.email.feature.notification.resources.api.sent_folder_not_found_title
import app.smallthings.email.feature.notification.resources.api.getString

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
 * Icon for the 'Sent Folder Not Found' notification.
 */
internal expect val NotificationIcons.SentFolderNotFound: NotificationIcon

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
