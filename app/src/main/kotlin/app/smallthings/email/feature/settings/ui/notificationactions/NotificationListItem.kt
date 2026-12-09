package app.smallthings.email.legacy.ui.settings.notificationactions

import app.smallthings.email.legacy.notification.NotificationAction

internal sealed interface NotificationListItem {
    data class Action(
        val action: NotificationAction,
    ) : NotificationListItem

    data object Cutoff : NotificationListItem
}

internal val NotificationListItem.key: String
    get() = when (this) {
        is NotificationListItem.Action -> "action:${action.token}"
        NotificationListItem.Cutoff -> "cutoff"
    }
