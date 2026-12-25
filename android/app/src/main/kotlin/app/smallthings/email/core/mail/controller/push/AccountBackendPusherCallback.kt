package app.smallthings.email.legacy.controller.push

import app.smallthings.email.legacy.backend.api.BackendPusherCallback
import app.smallthings.email.legacy.controller.MessagingController
import kotlinx.coroutines.Job
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFolderTrackingRepository

private const val TAG = "AccountBackendPusherCallback"

class AccountBackendPusherCallback(
    private val messagingController: MessagingController,
    private val pushFolderTrackingRepository: PushFolderTrackingRepository,
    private val accountId: AccountId,
    private val logger: Logger,
) : BackendPusherCallback {
    override fun onPushEvent(folderServerId: String, lifetime: Job) {
        messagingController.synchronizeMailboxBlocking(accountId, folderServerId, lifetime)
    }

    override fun onPushError(exception: Exception) {
        messagingController.handleException(accountId, exception)
    }

    override suspend fun onPushNotSupported() {
        logger.verbose(TAG) { "Push not supported for account $accountId. Disabling push." }
        pushFolderTrackingRepository.disable(accountId)
    }
}
