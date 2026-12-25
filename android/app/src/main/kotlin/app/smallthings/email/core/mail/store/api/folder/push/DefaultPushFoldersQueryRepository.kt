package app.smallthings.email.compat.legacy.mailstore.folder.push

import app.smallthings.email.compat.legacy.mailstore.FolderSettingsChangedListener
import app.smallthings.email.compat.legacy.mailstore.ListenableMessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.components.core.outcome.fold
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFoldersQueryRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderDetailsRepository

private const val TAG = "DefaultPushFoldersQueryRepository"

class DefaultPushFoldersQueryRepository(
    private val logger: Logger,
    private val messageStoreManager: MessageStoreManager,
    private val remoteFolderDetailsRepository: RemoteFolderDetailsRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PushFoldersQueryRepository {
    override fun observeAllByAccountId(accountId: AccountId): Flow<Outcome<List<RemoteFolder>, FolderError>> =
        messageStoreManager.observeFolderChanges(accountId) { getAllByAccountId(accountId) }.flowOn(ioDispatcher)

    override suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError> {
        logger.verbose(TAG) { "Querying push folders" }
        return remoteFolderDetailsRepository.getPushByAccountId(accountId).fold(
            onSuccess = { if (it.isEmpty()) Outcome.failure(FolderError.NotFound) else Outcome.success(it) },
            onFailure = { Outcome.failure(it) },
        )
    }
}

// Register before the first snapshot. Only invalidations are conflated, so
// notifications during a query schedule one serial reread, never parallel I/O.
internal fun <T> MessageStoreManager.observeFolderChanges(
    accountId: AccountId,
    read: suspend (ListenableMessageStore) -> T,
): Flow<T> = callbackFlow<ListenableMessageStore> {
    val store = getMessageStore(accountId)
    val listener = FolderSettingsChangedListener { trySend(store) }
    store.addFolderSettingsChangedListener(listener)
    trySend(store)
    awaitClose { store.removeFolderSettingsChangedListener(listener) }
}.buffer(Channel.CONFLATED).map(read).distinctUntilChanged()
