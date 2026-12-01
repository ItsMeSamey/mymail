package app.smallthings.email.core.preference.notification

import app.smallthings.email.core.preference.PreferenceManager

enum class NotificationSettingKey(val value: String) {

    QuietTimeEnds("quietTimeEnds"),
    QuietTimeStarts("quietTimeStarts"),
    QuietTimeEnabled("quietTimeEnabled"),
    NotificationDuringQuietTimeEnabled("notificationDuringQuietTimeEnabled"),
    MessageActionsOrder("messageActionsOrder"),
    MessageActionsCutoff("messageActionsCutoff"),
    IsSummaryDeleteActionEnabled("isSummaryDeleteActionEnabled"),
    NotificationQuickDeleteBehaviour("notificationQuickDelete"),
    LockScreenNotificationVisibility("lockScreenNotificationVisibility"),
    ShowContactPictureInNotification("showContactPictureInNotification"),
}
interface NotificationPreferenceManager : PreferenceManager<NotificationPreference>
