package app.smallthings.email.compat.legacy.mailstore.folder

import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.mailstore.RemoteFolderTypeMapper.toFolderType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.common.exception.MessagingException
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository

private const val TAG = "DefaultRemoteFolderQueryRepository"

private const val LOG_ID = "[repository][remote-folder]"

class DefaultRemoteFolderQueryRepository(
    private val logger: Logger,
    private val messageStoreManager: MessageStoreManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RemoteFolderQueryRepository {
    override suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError> =
        withContext(ioDispatcher) {
            logger.verbose(TAG) { "$LOG_ID getting all remote folders for account '$accountId'" }
            try {
                val messageStore = messageStoreManager.getMessageStore(accountId)
                Outcome.success(
                    messageStore.getFolders(excludeLocalOnly = true) { folder ->
                        RemoteFolder(
                            id = folder.id,
                            serverId = folder.serverIdOrThrow(),
                            name = folder.name,
                            type = folder.type.toFolderType(),
                        )
                    },
                )
            } catch (e: MessagingException) {
                logger.error(tag = TAG, throwable = e) {
                    "$LOG_ID Failed to get remote folders for account '$accountId'"
                }

                Outcome.failure(FolderError.FailedToQueryDatabase(message = "Failed to query database.", throwable = e))
            } catch (e: IllegalStateException) {
                logger.error(tag = TAG, throwable = e) {
                    "$LOG_ID Failed to get remote folders for account '$accountId'"
                }
                Outcome.failure(FolderError.AccountNotFound(throwable = e))
            }
        }
}
