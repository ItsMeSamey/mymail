package app.smallthings.email.legacy.notification

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.preference.GeneralSettingsManager
import org.smallthingz.ui.NativeMailNotification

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
        MailNativeLibrary.load()
        val plan = NativeMailNotification.summary(
            data.activeNotifications.size,
            data.newMessagesCount,
            data.account.hasArchiveFolder(),
            interactionSettings.isConfirmDeleteFromNotification,
        )
        return SummaryInboxNotificationData(
            notificationId = NotificationIds.getNewMailSummaryNotificationId(data.account.accountNumber),
            isSilent = silent,
            timestamp = timestamp,
            content = List(NativeMailNotification.lineCount(plan)) { index -> data.activeNotifications[index].content.summary },
            additionalMessagesCount = NativeMailNotification.additionalCount(plan),
            messageReferences = data.activeMessageReferences,
            actions = PortableNotificationPresentation.summaryActions(plan),
            wearActions = PortableNotificationPresentation.summaryWearActions(plan),
        )
    }
}
