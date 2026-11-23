package app.smallthings.email.legacy.controller.push

import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.controller.MessagingController
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFolderTrackingRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFoldersQueryRepository

internal class AccountPushControllerFactory(
    private val backendManager: BackendManager,
    private val messagingController: MessagingController,
    private val pushFolderTrackingRepository: PushFolderTrackingRepository,
    private val pushFoldersQueryRepository: PushFoldersQueryRepository,
    private val logger: Logger,
) {
    fun create(accountId: AccountId): AccountPushController {
        return AccountPushController(
            backendManager,
            pushFoldersQueryRepository,
            backendPusherCallback = AccountBackendPusherCallback(
                messagingController = messagingController,
                pushFolderTrackingRepository = pushFolderTrackingRepository,
                accountId = accountId,
                logger = logger,
            ),
            accountId = accountId,
            logger = logger,
        )
    }
}
