package app.smallthings.email.compat.legacy.mailstore.folder

import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.mailstore.FolderDetailsAccessor
import app.smallthings.email.compat.legacy.mailstore.MessageStore
import kotlinx.coroutines.CancellationException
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

class DefaultRemoteFolderQueryRepository(
    logger: Logger,
    messageStoreManager: MessageStoreManager,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RemoteFolderQueryRepository {
    private val catalog = RemoteCatalog(logger, messageStoreManager, ioDispatcher)

    override suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError> =
        catalog.read(accountId) { getFolders(excludeLocalOnly = true) { it.remoteFolder() } }
}

internal fun FolderDetailsAccessor.remoteFolder() = RemoteFolder(id, serverIdOrThrow(), name, type.remoteType)

internal class RemoteCatalog(
    private val logger: Logger,
    private val stores: MessageStoreManager,
    private val dispatcher: CoroutineDispatcher,
) {
    suspend fun <T> read(accountId: AccountId, query: MessageStore.() -> List<T>): Outcome<List<T>, FolderError> =
        withContext(dispatcher) {
            try {
                Outcome.success(stores.getMessageStore(accountId).query())
            } catch (e: CancellationException) {
                throw e
            } catch (e: MessagingException) {
                logger.error(tag = "RemoteCatalog", throwable = e) { "Remote folder query failed" }
                Outcome.failure(FolderError.FailedToQueryDatabase(message = "Failed to query database.", throwable = e))
            } catch (e: IllegalStateException) {
                logger.error(tag = "RemoteCatalog", throwable = e) { "Folder store unavailable" }
                Outcome.failure(FolderError.AccountNotFound(throwable = e))
            }
        }
}
