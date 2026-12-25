package app.smallthings.email.feature.notification.api.ui.icon

/**
 * Represents the icon to be displayed for a notification.
 *
 * This class allows specifying different icons for system notifications and in-app notifications.
 * At least one type of icon must be provided.
 *
 * @property systemNotificationIcon The icon to be used for system notifications.
 * @property inAppNotificationIcon The icon to be used for in-app notifications.
 */
data class NotificationIcon(
    val systemNotificationIcon: SystemNotificationIcon? = null,
    val inAppNotificationIcon: Int? = null,
) {

    init {
        check(systemNotificationIcon != null || inAppNotificationIcon != null) {
            "Both systemNotificationIcon and inAppNotificationIcon are null. " +
                "You must specify at least one type of icon."
        }
    }
}

/**
 * Represents a set of icons specifically designed for notifications within the application.
 *
 * This object serves as a namespace for various notification icons, allowing for easy access
 * and organization of these visual assets. Each property within this object is expected to
 * represent a specific notification icon.
 */
internal object NotificationIcons

typealias SystemNotificationIcon = Int
