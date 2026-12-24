package app.smallthings.email.legacy.notification

import app.smallthings.email.core.preference.GeneralSettingsManager

internal class SummaryNotificationDataCreator(
    private val singleMessageNotificationDataCreator: SingleMessageNotificationDataCreator,
    private val generalSettingsManager: GeneralSettingsManager,
) {
    private val interactionSettings get() = generalSettingsManager.getConfig().interaction

    fun createSummaryNotificationData(data: NotificationData, silent: Boolean): SummaryNotificationData {
        val timestamp = data.activeNotifications.first().timestamp
        return if (data.isSingleMessageNotification) {
            singleMessageNotificationDataCreator.createSummarySingleNotificationData(data, timestamp, silent)
        } else {
            createSummaryInboxNotificationData(data, timestamp, silent)
        }
    }

    private fun createSummaryInboxNotificationData(
        data: NotificationData,
        timestamp: Long,
        silent: Boolean,
    ): SummaryNotificationData {
        val plan = NotificationActionPlan.summary(
            data.account.hasArchiveFolder(),
            interactionSettings.isConfirmDeleteFromNotification,
        )
        return SummaryInboxNotificationData(
            notificationId = NotificationIds.getNewMailSummaryNotificationId(data.account.accountNumber),
            isSilent = silent,
            timestamp = timestamp,
            content = data.activeNotifications.take(MAX_LINES).map { it.content.summary },
            additionalMessagesCount = (data.newMessagesCount - MAX_LINES).coerceAtLeast(0),
            messageReferences = data.activeMessageReferences,
            actionPlan = plan,
        )
    }
}

private const val MAX_LINES = 5
