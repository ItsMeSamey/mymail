package app.smallthings.email.legacy.notification

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.preference.GeneralSettingsManager
import org.smallthingz.ui.NativeMailNotification
import org.smallthingz.ui.NativeUi

private const val MAX_NUMBER_OF_MESSAGES_FOR_SUMMARY_NOTIFICATION = 5

internal class SummaryNotificationDataCreator(
    private val singleMessageNotificationDataCreator: SingleMessageNotificationDataCreator,
    private val generalSettingsManager: GeneralSettingsManager,
) {
    private val interactionSettings get() = generalSettingsManager.getConfig().interaction

    fun createSummaryNotificationData(data: NotificationData, silent: Boolean): SummaryNotificationData {
        val timestamp = data.latestTimestamp
        return if (data.isSingleMessageNotification) {
            createSummarySingleNotificationData(data, timestamp, silent)
        } else {
            createSummaryInboxNotificationData(data, timestamp, silent)
        }
    }

    private fun createSummarySingleNotificationData(
        data: NotificationData,
        timestamp: Long,
        silent: Boolean,
    ): SummaryNotificationData {
        return singleMessageNotificationDataCreator.createSummarySingleNotificationData(data, timestamp, silent)
    }

    private fun createSummaryInboxNotificationData(
        data: NotificationData,
        timestamp: Long,
        silent: Boolean,
    ): SummaryNotificationData {
        val plan = if (NativeUi.hasComponent(NativeUi.MAIL_NOTIFICATIONS)) {
            NativeMailNotification.summary(
                data.activeNotifications.size,
                data.newMessagesCount,
                data.account.hasArchiveFolder(),
                interactionSettings.isConfirmDeleteFromNotification,
            )
        } else {
            -1L
        }
        val lines = if (plan >= 0) {
            NativeMailNotification.lineCount(plan)
        } else {
            minOf(MAX_NUMBER_OF_MESSAGES_FOR_SUMMARY_NOTIFICATION, data.activeNotifications.size)
        }
        return SummaryInboxNotificationData(
            notificationId = NotificationIds.getNewMailSummaryNotificationId(data.account.accountNumber),
            isSilent = silent,
            timestamp = timestamp,
            content = List(lines) { index -> data.activeNotifications[index].content.summary },
            additionalMessagesCount = if (plan >= 0) {
                NativeMailNotification.additionalCount(plan)
            } else {
                data.additionalMessagesCount
            },
            messageReferences = data.activeMessageReferences,
            actions = createSummaryNotificationActions(plan),
            wearActions = createSummaryWearNotificationActions(data.account, plan),
        )
    }

    private fun createSummaryNotificationActions(plan: Long): List<SummaryNotificationAction> {
        if (plan >= 0) return PortableNotificationPresentation.summaryActions(plan)

        return buildList {
            add(SummaryNotificationAction.MarkAsRead)

            add(SummaryNotificationAction.Delete)
        }
    }

    private fun createSummaryWearNotificationActions(
        account: LegacyAccount,
        plan: Long,
    ): List<SummaryWearNotificationAction> {
        if (plan >= 0) return PortableNotificationPresentation.summaryWearActions(plan)

        return buildList {
            add(SummaryWearNotificationAction.MarkAsRead)

            if (isDeleteActionAvailableForWear()) {
                add(SummaryWearNotificationAction.Delete)
            }

            if (account.hasArchiveFolder()) {
                add(SummaryWearNotificationAction.Archive)
            }
        }
    }

    // We don't support confirming actions on Wear devices. So don't show the action when confirmation is enabled.
    private fun isDeleteActionAvailableForWear(): Boolean {
        return !interactionSettings.isConfirmDeleteFromNotification
    }

    private val NotificationData.latestTimestamp: Long
        get() = activeNotifications.first().timestamp

    private val NotificationData.additionalMessagesCount: Int
        get() = (newMessagesCount - MAX_NUMBER_OF_MESSAGES_FOR_SUMMARY_NOTIFICATION).coerceAtLeast(0)
}
