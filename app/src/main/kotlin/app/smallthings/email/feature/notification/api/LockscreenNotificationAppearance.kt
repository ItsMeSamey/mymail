package app.smallthings.email.feature.notification.api

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.notification.api.content.Notification
import app.smallthings.email.feature.notification.api.dismisser.NotificationDismisser
import app.smallthings.email.feature.notification.api.sender.NotificationSender
import app.smallthings.email.feature.notification.resources.api.Res
import app.smallthings.email.feature.notification.resources.api.StringResource
import app.smallthings.email.feature.notification.resources.api.notification_channel_messages_description
import app.smallthings.email.feature.notification.resources.api.notification_channel_messages_title
import app.smallthings.email.feature.notification.resources.api.notification_channel_miscellaneous_description
import app.smallthings.email.feature.notification.resources.api.notification_channel_miscellaneous_title
import app.smallthings.email.feature.notification.resources.api.notification_channel_push_description
import app.smallthings.email.feature.notification.resources.api.notification_channel_push_title

/**
 * Defines the appearance of notifications on the lock screen.
 */
sealed interface LockscreenNotificationAppearance {
    /**
     * No notifications are shown on the lock screen.
     */
    data object None : LockscreenNotificationAppearance

    /**
     * Only the app name is shown on the lock screen for new messages.
     */
    data object AppName : LockscreenNotificationAppearance

    /**
     * All the notification content's is shown on the lock screen.
     */
    data object Public : LockscreenNotificationAppearance

    /**
     * The number of new messages is shown on the lock screen.
     */
    data object MessageCount : LockscreenNotificationAppearance

    /**
     * The names of the senders of new messages are shown on the lock screen.
     */
    data class SenderNames(val senderNames: String) : LockscreenNotificationAppearance
}

/**
 * Represents the different notification channels used by the application.
 *
 * Each sealed class variant defines a specific type of notification channel with its unique [id].
 *
 * @property id The unique identifier for the notification channel.
 * @property name The user-visible name of the channel.
 * @property description The user-visible description of the channel.
 * @property importance The importance level of the channel.
 */
sealed class NotificationChannel(
    val id: String,
    val name: StringResource,
    val description: StringResource,
    val importance: NotificationChannelImportance,
) {
    /**
     * Represents a notification channel for new messages.
     *
     * @property accountId The [AccountId] of the account associated with these messages.
     * @property suffix An optional suffix to further differentiate the channel, e.g., for different folder types.
     */
    data class Messages(
        val accountId: AccountId,
        val suffix: String,
    ) : NotificationChannel(
        id = "messages_channel_$accountId$suffix",
        name = Res.string.notification_channel_messages_title,
        description = Res.string.notification_channel_messages_description,
        importance = NotificationChannelImportance.Default,
    )

    /**
     * Represents a notification channel for miscellaneous notifications.
     *
     * This channel is used for notifications that don't fit into other specific categories.
     * The channel ID is "misc" if no account is specified, or "miscellaneous_channel_[accountId]" if an
     * account is provided.
     *
     * @property accountId The [AccountId] of the account associated with these notifications, if applicable.
     */
    data class Miscellaneous(
        val accountId: AccountId? = null,
    ) : NotificationChannel(
        id = if (accountId == null) {
            "misc"
        } else {
            "miscellaneous_channel_$accountId"
        },
        name = Res.string.notification_channel_miscellaneous_title,
        description = Res.string.notification_channel_miscellaneous_description,
        importance = NotificationChannelImportance.Low,
    )

    /**
     * Represents a notification channel for push service messages.
     *
     * This channel is used for notifications related to the background push service,
     * such as connection status or errors.
     */
    data object PushService : NotificationChannel(
        id = "push",
        name = Res.string.notification_channel_push_title,
        description = Res.string.notification_channel_push_description,
        importance = NotificationChannelImportance.Low,
    )
}

/**
 * Represents the importance level of a notification channel.
 *
 * These levels correspond to the Android notification channel importance constants.
 * @see NotificationChannelImportance.None
 * @see NotificationChannelImportance.Min
 * @see NotificationChannelImportance.Low
 * @see NotificationChannelImportance.Default
 * @see NotificationChannelImportance.High
 */
enum class NotificationChannelImportance {
    /**
     * A notification with no importance: does not show in the notification panel.
     */
    None,

    /**
     * Min notification importance: only shows in the notification panel, below the fold.
     *
     * **Android**: This should not be used with `Service.startForeground` since a foreground service is
     * supposed to be something the user cares about so it does not make semantic sense to mark its notification
     * as minimum importance.
     *
     * If you do this as of Android version `Build.VERSION_CODES.O`, the system will show a higher-priority
     * notification about your app running in the background.
     */
    Min,

    /**
     * Low notification importance: Shows in the shade, and potentially in the status bar, but is not
     * audibly intrusive.
     */
    Low,

    /**
     * Default notification importance: shows everywhere, makes noise, but does not visually intrude.
     */
    Default,

    /**
     * Higher notification importance: shows everywhere, makes noise and peeks. May use full screen intents.
     */
    High,
}

// TODO: Properly handle notification groups, adding summary, etc.
data class NotificationGroup(
    val key: NotificationGroupKey,
    val summary: String,
)

/**
 * Represents a key for a notification group.
 *
 * This class is used to uniquely identify a group of notifications that should be displayed together.
 * For example, all notifications related to a specific account could be grouped together using a
 * NotificationGroupKey.
 *
 * @param value The string value of the notification group key.
 */
@JvmInline
value class NotificationGroupKey(val value: String)

/**
 * Represents a unique identifier for a notification.
 *
 * This value class wraps an [Int] to provide type safety for notification IDs.
 * It also implements [Comparable] by delegating to the underlying [Int] value,
 * allowing for natural comparison of notification IDs.
 *
 * @property value The integer value of the notification ID.
 */
@JvmInline
value class NotificationId(val value: Int) : Comparable<Int> by value {
    companion object {
        val Undefined = NotificationId(Int.MIN_VALUE)
    }
}

/**
 * Manages sending and dismissing notifications.
 *
 * This interface combines the functionalities of [NotificationSender] and [NotificationDismisser]
 * to provide a unified API for notification management.
 */
interface NotificationManager : NotificationSender, NotificationDismisser

/**
 * A registry for managing notifications and their corresponding IDs.
 *
 * It establishes and maintains the correlation between a [Notification] object
 * and its unique [NotificationId].
 * This can also be used to track which notifications are currently being displayed
 * to the user.
 */
interface NotificationRegistry {
    /**
     * Retrieves a [Notification] object based on its [notificationId].
     *
     * @param notificationId The ID of the notification to retrieve.
     * @return The [Notification] object associated with the given [notificationId],
     * or `null` if no such notification exists.
     */
    operator fun get(notificationId: NotificationId): Notification?

    /**
     * Retrieves the [NotificationId] associated with the given [notification].
     *
     * @param notification The notification for which to retrieve the ID.
     * @return The [NotificationId] if the notification is registered, or `null` otherwise.
     */
    operator fun get(notification: Notification): NotificationId?

    /**
     * Registers a notification and returns its unique ID.
     *
     * If the provided [notification] is already registered, this function will effectively
     * return its known [NotificationId].
     *
     * @param notification The [Notification] object to register.
     * @return The unique [NotificationId] assigned to the registered notification.
     */
    suspend fun register(notification: Notification): NotificationId

    /**
     * Unregisters a [Notification] by its [NotificationId].
     *
     * @param notificationId The ID of the notification to unregister.
     */
    fun unregister(notificationId: NotificationId)

    /**
     * Unregisters a previously registered notification.
     *
     * @param notification The [Notification] object to unregister.
     */
    fun unregister(notification: Notification)

    /**
     * Checks if a specific notification is currently registered.
     *
     * @param notification The [Notification] object to check.
     * @return `true` if the notification is registered, `false` otherwise.
     */
    operator fun contains(notification: Notification): Boolean

    /**
     * Checks if a notification with the given [notificationId] is currently registered.
     *
     * @param notificationId The ID of the notification to check.
     * @return `true` if the notification is registered, `false` otherwise.
     */
    operator fun contains(notificationId: NotificationId): Boolean
}
