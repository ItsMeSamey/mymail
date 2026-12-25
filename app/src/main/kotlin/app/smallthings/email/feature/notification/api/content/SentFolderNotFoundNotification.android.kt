package app.smallthings.email.feature.notification.api.content

import androidx.annotation.Discouraged
import app.smallthings.email.android.R
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.notification.api.LockscreenNotificationAppearance
import app.smallthings.email.feature.notification.api.NotificationChannel
import app.smallthings.email.feature.notification.api.NotificationGroup
import app.smallthings.email.feature.notification.api.NotificationSeverity
import app.smallthings.email.feature.notification.api.ui.action.NotificationAction
import app.smallthings.email.feature.notification.api.ui.icon.CertificateError
import app.smallthings.email.feature.notification.api.ui.icon.FailedToCreate
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcon
import app.smallthings.email.feature.notification.api.ui.icon.NotificationIcons
import app.smallthings.email.feature.notification.api.ui.style.InAppNotificationStyle
import app.smallthings.email.feature.notification.api.ui.style.SystemNotificationStyle
import app.smallthings.email.feature.notification.resources.api.Res
import app.smallthings.email.feature.notification.resources.api.getString
import app.smallthings.email.feature.notification.resources.api.notification_certificate_error_public
import app.smallthings.email.feature.notification.resources.api.notification_certificate_error_text
import app.smallthings.email.feature.notification.resources.api.notification_certificate_error_title
import app.smallthings.email.feature.notification.resources.api.notification_notify_error_text
import app.smallthings.email.feature.notification.resources.api.notification_notify_error_title
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal val NotificationIcons.SentFolderNotFound: NotificationIcon
    get() = NotificationIcon(inAppNotificationIcon = R.drawable.ic_warning)

/**
 * Represents a notification that can be displayed to the user.
 *
 * This interface defines the common properties that all notifications must have.
 * Must not be directly implemented. You must extend [AppNotification] instead.
 *
 * @property accountId The account associated with the notification.
 * @property title The title of the notification.
 * @property accessibilityText The text to be used for accessibility purposes.
 * @property contentText The main content text of the notification, can be null.
 * @property severity The severity level of the notification.
 * @property createdAt The date and time when the notification was created.
 * @property actions A set of actions that can be performed on the notification.
 * @property icon The notification icon.
 * @see AppNotification
 */
sealed interface Notification {
    val accountId: AccountId?
    val title: String
    val accessibilityText: String
    val contentText: String?
    val severity: NotificationSeverity
    val createdAt: LocalDateTime
    val actions: Set<NotificationAction>
    val icon: NotificationIcon
}

/**
 * The abstract implementation of [Notification], representing an app notification.
 * This abstraction is meant to provide default properties implementation to easy the app notification creation.
 *
 * @property accessibilityText The text that will be read by accessibility services.
 * Defaults to the notification's title.
 * @property createdAt The timestamp when the notification was created. Defaults to the current UTC time.
 * @property actions A set of actions that can be performed on the notification. Defaults to an empty set.
 * @see Notification
 */
abstract class AppNotification : Notification {
    override val accessibilityText: String get() = title

    @OptIn(ExperimentalTime::class)
    override val createdAt: LocalDateTime = Clock.System.now().toLocalDateTime(timeZone = TimeZone.UTC)
    override val actions: Set<NotificationAction> = emptySet()
}

/**
 * Represents a notification displayed by the system, **requiring user permission**.
 * This type of notification can appear on the lock screen.
 *
 * @property subText Additional text displayed below the content text, can be null.
 * @property channel The notification channel to which this notification belongs.
 * @property group The notification group to which this notification belongs, can be null.
 * @property systemNotificationStyle The style of the system notification.
 * Defaults to [SystemNotificationStyle.Undefined].
 * @see LockscreenNotificationAppearance
 * @see SystemNotificationStyle
 * @see app.smallthings.email.feature.notification.api.ui.style.systemNotificationStyle
 */
interface SystemNotification : Notification {
    val subText: String? get() = null
    val channel: NotificationChannel
    val group: NotificationGroup? get() = null
    val systemNotificationStyle: SystemNotificationStyle get() = SystemNotificationStyle.Undefined

    /**
     * Converts this notification to a [LockscreenNotification].
     *
     * This function should be overridden by subclasses that can be displayed on the lockscreen.
     * If the notification should not be displayed on the lockscreen, this function should return `null`.
     *
     * @return The [LockscreenNotification] representation of this notification, or `null` if it should not be
     * displayed on the lockscreen.
     */
    fun asLockscreenNotification(): LockscreenNotification? = null

    /**
     * Represents a notification that can be displayed on the lock screen.
     *
     * @property notification The system notification to be displayed.
     * @property lockscreenNotificationAppearance The appearance of the notification on the lock screen.
     * Defaults to [LockscreenNotificationAppearance.Public].
     */
    data class LockscreenNotification(
        val notification: SystemNotification,
        val lockscreenNotificationAppearance: LockscreenNotificationAppearance =
            LockscreenNotificationAppearance.Public,
    )
}

/**
 * Represents a notification displayed within the application.
 *
 * @property inAppNotificationStyle The style of the in-app notification.
 * Defaults to [InAppNotificationStyle.Undefined].
 * @see InAppNotificationStyle
 * @see app.smallthings.email.feature.notification.api.ui.style.inAppNotificationStyle
 */
interface InAppNotification : Notification {
    val inAppNotificationStyle: InAppNotificationStyle get() = InAppNotificationStyle.Undefined
}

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

object NotificationFactoryCoroutineCompat {
    @JvmStatic
    @Discouraged("Should not be used outside a Java class.")
    fun <T> create(builder: suspend () -> T): T = runBlocking { builder() }
}
