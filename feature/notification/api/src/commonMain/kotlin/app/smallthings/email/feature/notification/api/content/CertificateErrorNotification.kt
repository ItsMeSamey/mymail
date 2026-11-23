package app.smallthings.email.feature.notification.api.content

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.notification.api.NotificationChannel
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.icon.CertificateError
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcon
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcons
import app.smallthings.email.feature.notification.resources.api.Res
import app.smallthings.email.feature.notification.resources.api.notification_certificate_error_public
import app.smallthings.email.feature.notification.resources.api.notification_certificate_error_text
import app.smallthings.email.feature.notification.resources.api.notification_certificate_error_title
import app.smallthings.email.feature.notification.resources.api.getString

/**
 * Notification for certificate errors.
 *
 * This notification is shown when there's an issue with a server's certificate,
 * preventing secure communication. It prompts the user to update their server settings.
 */
@ConsistentCopyVisibility
data class CertificateErrorNotification private constructor(
    val isIncomingServerError: Boolean,
    override val accountId: AccountId,
    val accountNumber: Int,
    override val title: String,
    override val contentText: String,
    val lockScreenTitle: String,
    override val channel: NotificationChannel,
    override val icon: NotificationIcon = NotificationIcons.CertificateError,
) : AppNotification(), SystemNotification, InAppNotification {
    override val severity: NotificationSeverity = NotificationSeverity.Fatal
    override val actions: Set<NotificationAction> = setOf(
        if (isIncomingServerError) {
            NotificationAction.UpdateIncomingServerSettings(accountId, accountNumber)
        } else {
            NotificationAction.UpdateOutgoingServerSettings(accountId, accountNumber)
        },
    )

    override fun asLockscreenNotification(): SystemNotification.LockscreenNotification =
        SystemNotification.LockscreenNotification(
            notification = copy(title = lockScreenTitle, contentText = lockScreenTitle),
        )

    companion object {
        /**
         * Creates a [CertificateErrorNotification].
         *
         * @param accountId The [AccountId] of the account associated with the notification.
         * @param accountDisplayName The display name of the account associated with the notification.
         * @return A [CertificateErrorNotification] instance.
         */
        suspend operator fun invoke(
            accountId: AccountId,
            accountDisplayName: String,
            accountNumber: Int,
            isIncomingServerError: Boolean,
        ): CertificateErrorNotification = CertificateErrorNotification(
            isIncomingServerError = isIncomingServerError,
            accountId = accountId,
            accountNumber = accountNumber,
            title = getString(resource = Res.string.notification_certificate_error_title, accountDisplayName),
            lockScreenTitle = getString(resource = Res.string.notification_certificate_error_public),
            contentText = getString(resource = Res.string.notification_certificate_error_text),
            channel = NotificationChannel.Miscellaneous(accountId = accountId),
        )
    }
}
