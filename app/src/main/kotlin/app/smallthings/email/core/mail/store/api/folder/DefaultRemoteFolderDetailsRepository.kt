package app.smallthings.email.compat.legacy.mailstore.folder

import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.RemoteFolderDetails
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderDetailsRepository

class DefaultRemoteFolderDetailsRepository(
    logger: Logger,
    messageStoreManager: MessageStoreManager,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RemoteFolderDetailsRepository {
    private val catalog = RemoteCatalog(logger, messageStoreManager, ioDispatcher)

    override suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolderDetails>, FolderError> =
        catalog.read(accountId) {
            getFolders(excludeLocalOnly = true) { folder ->
                RemoteFolderDetails(
                    folder = folder.remoteFolder(),
                    isInTopGroup = folder.isInTopGroup,
                    isSyncEnabled = folder.isSyncEnabled,
                    isVisible = folder.isVisible,
                    isNotificationsEnabled = folder.isNotificationsEnabled,
                    isPushEnabled = folder.isPushEnabled,
                )
            }
        }

    override suspend fun getPushByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError> =
        catalog.read(accountId) { getPushFolders() }
}
