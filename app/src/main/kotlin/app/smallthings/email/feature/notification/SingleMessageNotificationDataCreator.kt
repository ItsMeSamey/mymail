package app.smallthings.email.legacy.notification

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.preference.NotificationQuickDelete
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.notification.NotificationPreferenceManager
import app.smallthings.email.feature.account.AccountId
import org.smallthingz.ui.NativeMailNotification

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

        val plan = nativePlan(account)
        return SingleNotificationData(
            notificationId = notificationId,
            isSilent = true,
            timestamp = timestamp,
            content = content,
            actions = PortableNotificationPresentation.singleActions(plan),
            wearActions = PortableNotificationPresentation.singleWearActions(plan),
            addLockScreenNotification = addLockScreenNotification,
        )
    }

    fun createSummarySingleNotificationData(
        data: NotificationData,
        timestamp: Long,
        silent: Boolean,
    ): SummarySingleNotificationData {
        val plan = nativePlan(data.account)
        return SummarySingleNotificationData(
            SingleNotificationData(
                notificationId = getNotificationId(data.account.id),
                isSilent = silent,
                timestamp = timestamp,
                content = data.activeNotifications.first().content,
                actions = PortableNotificationPresentation.singleActions(plan),
                wearActions = PortableNotificationPresentation.singleWearActions(plan),
                addLockScreenNotification = false,
            ),
        )
    }

    private fun nativePlan(account: LegacyAccount): Long {
        MailNativeLibrary.load()
        val notification = notificationSettings
        val interaction = interactionSettings
        return NativeMailNotification.single(
            PortableNotificationPresentation.preferenceOrder(notification.messageActionsOrder),
            notification.messageActionsCutoff,
            account.hasArchiveFolder(),
            account.hasSpamFolder(),
            notification.notificationQuickDeleteBehaviour != NotificationQuickDelete.NEVER,
            interaction.isConfirmDeleteFromNotification,
            interaction.isConfirmSpam,
        ).toLong()
    }

    private fun getNotificationId(accountId: AccountId) = notificationIdRegistry
        .getOrAllocate(accountId, AccountNotificationKind.NewMailSummary).value
}
