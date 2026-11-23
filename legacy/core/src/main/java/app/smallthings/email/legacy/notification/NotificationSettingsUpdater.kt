package app.smallthings.email.legacy.notification

import android.os.Build
import androidx.annotation.RequiresApi
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.notification.NotificationSettings
import app.smallthings.email.feature.account.AccountIdFactory

/**
 * Update accounts with notification settings read from their "Messages" `NotificationChannel`.
 */
class NotificationSettingsUpdater(
    private val notificationChannelManager: NotificationChannelManager,
    private val notificationConfigurationConverter: NotificationConfigurationConverter,
    private val accountManager: LegacyAccountManager,
) {
    fun updateNotificationSettings(accountUuids: Collection<String>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        accountUuids
            .mapNotNull { accountUuid -> accountManager.findById(AccountIdFactory.of(accountUuid)) }
            .forEach { account ->
                val notificationSettings = updateNotificationSettings(account)
                if (notificationSettings != null && notificationSettings != account.notificationSettings) {
                    accountManager.updateSync(account.id) { it.copy(notificationSettings = notificationSettings) }
                }
            }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    fun updateNotificationSettings(account: LegacyAccount): NotificationSettings? {
        val notificationConfiguration = notificationChannelManager.getNotificationConfiguration(
            account.id,
            account.messagesNotificationChannelVersion,
        ) ?: return null
        return notificationConfigurationConverter.convert(account, notificationConfiguration)
    }
}
