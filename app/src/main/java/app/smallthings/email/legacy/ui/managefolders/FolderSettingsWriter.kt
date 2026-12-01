package app.smallthings.email.legacy.ui.managefolders

import app.smallthings.email.piisafe.annotation.PiiSafe

import app.smallthings.email.compat.legacy.mailstore.FolderSettingsChangedListener
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderDetailsRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.PartialUpdatableFolderDetails
import app.smallthings.email.legacy.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.outcome.fold

internal class FolderSettingsWriter(
    private val repository: FolderDetailsRepository,
    private val appScope: CoroutineScope,
    private val stores: MessageStoreManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) {
    private val operations = Mutex()

    suspend fun load(accountId: AccountId, folderId: Long): FolderDetails? = operations.withLock {
        withContext(ioDispatcher) { loadDetails(accountId, folderId) }
    }

    /** Register before the first load so a commit racing initial display always produces another read. */
    suspend fun observe(accountId: AccountId, folderId: Long, receive: suspend (FolderDetails?) -> Unit) {
        callbackFlow {
            val listener = FolderSettingsChangedListener { trySend(Unit) }
            var retryDelay = 1_000L
            while (true) {
                val store = onRepositoryFailure(null) {
                    stores.getMessageStore(accountId).also { it.addFolderSettingsChangedListener(listener) }
                }
                trySend(Unit)
                if (store != null) {
                    awaitClose { store.removeFolderSettingsChangedListener(listener) }
                    return@callbackFlow
                }
                delay(retryDelay)
                retryDelay = (retryDelay * 2).coerceAtMost(30_000L)
            }
        }.buffer(Channel.CONFLATED).flowOn(ioDispatcher).firstOrNull {
            // Keep delivery in the same order as native write callbacks. A suspended old read
            // must not overwrite the readback of a newer native save.
            var retryDelay = 1_000L
            var read: FolderRead?
            do {
                read = operations.withLock {
                    val result = withContext(ioDispatcher) { readFolder(accountId, folderId) }
                    if (result != null) receive(result.details)
                    result
                }
                if (read == null) {
                    delay(retryDelay)
                    retryDelay = (retryDelay * 2).coerceAtMost(30_000L)
                }
            } while (read == null)
            read.details == null
        }
    }

    fun save(
        accountId: AccountId,
        update: PartialUpdatableFolderDetails,
        onComplete: (FolderSettingWriteResult) -> Unit,
    ) {
        // Take the lock or join its queue in admission order, before dispatching any database work.
        appScope.launch(start = CoroutineStart.UNDISPATCHED) {
            operations.withLock {
                val result = withContext(ioDispatcher) { saveAndReload(accountId, update) }
                withContext(mainDispatcher) { onComplete(result) }
            }
        }
    }

    private suspend fun saveAndReload(
        accountId: AccountId,
        update: PartialUpdatableFolderDetails,
    ): FolderSettingWriteResult {
        val saved = onRepositoryFailure(false) {
            repository.update(accountId, update).fold(onSuccess = { true }, onFailure = { false })
        }
        val details = loadDetails(accountId, update.folderId)
        return FolderSettingWriteResult(details, saved && details != null)
    }

    private suspend fun loadDetails(accountId: AccountId, folderId: Long): FolderDetails? =
        readFolder(accountId, folderId)?.details

    // A successful missing-row lookup closes the screen; a transient refresh failure retains its current values.
    private suspend fun readFolder(accountId: AccountId, folderId: Long): FolderRead? = onRepositoryFailure(null) {
        repository.findById(accountId, folderId).fold(onSuccess = { FolderRead(it) }, onFailure = { error ->
            if (error is FolderError.AccountNotFound || error == FolderError.NotFound) FolderRead(null) else null
        })
    }

    @PiiSafe.HasPii
    private data class FolderRead(val details: FolderDetails?)

    @Suppress("TooGenericExceptionCaught")
    private inline fun <T> onRepositoryFailure(fallback: T, operation: () -> T): T = try {
        operation()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Log.w("FolderSettingsWriter", "Folder settings operation failed")
        fallback
    }
}

@PiiSafe.HasPii
internal data class FolderSettingWriteResult(val details: FolderDetails?, val saved: Boolean)
