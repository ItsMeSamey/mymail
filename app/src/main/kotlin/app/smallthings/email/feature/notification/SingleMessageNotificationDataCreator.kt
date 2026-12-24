package app.smallthings.email.legacy.notification

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.preference.NotificationQuickDelete
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.notification.NotificationPreferenceManager
import app.smallthings.email.feature.account.AccountId

internal class SingleMessageNotificationDataCreator(
    private val interactionPreferences: InteractionSettingsPreferenceManager,
    private val notificationPreference: NotificationPreferenceManager,
    private val accountManager: LegacyAccountManager,
    private val notificationIdRegistry: AccountNotificationIdRegistry,
) {

    private val interactionSettings get() = interactionPreferences.getConfig()
    private val notificationSettings get() = notificationPreference.getConfig()

    fun createSingleNotificationData(
        accountId: AccountId,
        notificationId: Int,
        content: NotificationContent,
        timestamp: Long,
        addLockScreenNotification: Boolean,
    ): SingleNotificationData {
        val account = accountManager.findById(accountId)
            ?: throw IllegalArgumentException("Account not found")

        val plan = actionPlan(account)
        return SingleNotificationData(
            notificationId = notificationId,
            isSilent = true,
            timestamp = timestamp,
            content = content,
            actionPlan = plan,
            addLockScreenNotification = addLockScreenNotification,
        )
    }

    fun createSummarySingleNotificationData(
        data: NotificationData,
        timestamp: Long,
        silent: Boolean,
    ): SummarySingleNotificationData {
        val plan = actionPlan(data.account)
        return SummarySingleNotificationData(
            SingleNotificationData(
                notificationId = getNotificationId(data.account.id),
                isSilent = silent,
                timestamp = timestamp,
                content = data.activeNotifications.first().content,
                actionPlan = plan,
                addLockScreenNotification = false,
            ),
        )
    }

    private fun actionPlan(account: LegacyAccount): NotificationActionPlan {
        val notification = notificationSettings
        val interaction = interactionSettings
        return NotificationActionPlan.single(
            order = notification.messageActionsOrder,
            cutoff = notification.messageActionsCutoff,
            hasArchive = account.hasArchiveFolder(),
            hasSpam = account.hasSpamFolder(),
            phoneDelete = notification.notificationQuickDeleteBehaviour != NotificationQuickDelete.NEVER,
            confirmDelete = interaction.isConfirmDeleteFromNotification,
            confirmSpam = interaction.isConfirmSpam,
        )
    }

    private fun getNotificationId(accountId: AccountId) = notificationIdRegistry
        .getOrAllocate(accountId, AccountNotificationKind.NewMailSummary).value
}
