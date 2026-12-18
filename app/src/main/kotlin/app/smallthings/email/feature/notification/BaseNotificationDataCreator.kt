package app.smallthings.email.legacy.notification

import app.smallthings.email.core.android.account.LegacyAccount

internal class BaseNotificationDataCreator {

    fun createBaseNotificationData(notificationData: NotificationData): BaseNotificationData {
        val account = notificationData.account
        return BaseNotificationData(
            accountId = account.id,
            messagesNotificationChannelVersion = account.messagesNotificationChannelVersion,
            groupKey = NotificationGroupKeys.getGroupKey(account),
            accountName = account.name?.takeIf { it.isNotBlank() } ?: account.email,
            color = account.profile.color,
            newMessagesCount = notificationData.newMessagesCount,
            lockScreenNotificationData = LockScreenNotificationData.MessageCount,
            appearance = createNotificationAppearance(account),
        )
    }

    private fun createNotificationAppearance(account: LegacyAccount): NotificationAppearance {
        return with(account.notificationSettings) {
            val vibrationPattern = vibration.systemPattern.takeIf { vibration.isEnabled }
            NotificationAppearance(
                ringtone = ringtone.takeIf { isRingEnabled },
                vibrationPattern = vibrationPattern,
                ledColor = account.notificationSettings.light.toColor(account.profile.color),
            )
        }
    }
}
