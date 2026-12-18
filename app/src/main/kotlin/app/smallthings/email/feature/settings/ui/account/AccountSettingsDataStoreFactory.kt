package app.smallthings.email.legacy.ui.settings.account

import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.job.LegacyMailJobManager
import app.smallthings.email.legacy.notification.NotificationChannelManager
import app.smallthings.email.legacy.notification.NotificationController
import java.util.concurrent.ExecutorService
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager

class AccountSettingsDataStoreFactory(
    private val accountManager: LegacyAccountManager,
    private val jobManager: Lazy<LegacyMailJobManager>,
    private val executorService: ExecutorService,
    private val notificationChannelManager: NotificationChannelManager,
    private val notificationController: NotificationController,
    private val messagingController: MessagingController,
    private val logger: Logger,
) {
    fun create(account: LegacyAccount, saveImmediately: Boolean = false): AccountSettingsDataStore {
        return AccountSettingsDataStore(
            accountManager,
            executorService,
            account,
            jobManager,
            notificationChannelManager,
            notificationController,
            messagingController,
            logger,
            saveImmediately,
        )
    }
}
