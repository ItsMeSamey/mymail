package app.smallthings.email.legacy.ui.managefolders

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderDetailsRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.PartialUpdatableFolderDetails
import app.smallthings.email.legacy.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.outcome.fold

internal class FolderSettingsWriter(
    private val repository: FolderDetailsRepository,
    private val appScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) {
    private val operations = Mutex()

    suspend fun load(accountId: AccountId, folderId: Long): FolderDetails? = operations.withLock {
        withContext(ioDispatcher) { loadDetails(accountId, folderId) }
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
        onRepositoryFailure(null) {
            repository.findById(accountId, folderId).fold(onSuccess = { it }, onFailure = { null })
        }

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

internal data class FolderSettingWriteResult(val details: FolderDetails?, val saved: Boolean)
