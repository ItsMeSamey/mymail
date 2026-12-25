package app.smallthings.email.compat.legacy.mailstore.folder.push

import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.mailstore.MessageStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFolderTrackingRepository

private const val TAG = "DefaultPushFolderTrackingRepository"

private const val LOG_ID = "[repository][push-folder-tracking]"

class DefaultPushFolderTrackingRepository(
    private val logger: Logger,
    private val messageStoreManager: MessageStoreManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : PushFolderTrackingRepository {
    override fun observeEnabled(accountId: AccountId): Flow<Outcome<Boolean, FolderError>> =
        messageStoreManager.observeFolderChanges<Outcome<Boolean, FolderError>>(accountId) {
            Outcome.success(it.hasPushEnabledFolder())
        }.catch { cause ->
            if (cause is CancellationException || cause !is IllegalStateException) throw cause
            logger.error(tag = TAG, throwable = cause) { "$LOG_ID Failed to observe push" }
            emit(Outcome.failure(FolderError.AccountNotFound(cause)))
        }.flowOn(ioDispatcher)

    override suspend fun isEnabled(accountId: AccountId): Outcome<Boolean, FolderError> =
        access(accountId) { hasPushEnabledFolder() }

    override suspend fun disable(accountId: AccountId): Outcome<Unit, FolderError> =
        access(accountId) { setPushDisabled() }

    private suspend fun <T> access(
        accountId: AccountId,
        operation: MessageStore.() -> T,
    ): Outcome<T, FolderError> = withContext(ioDispatcher) {
        try {
            Outcome.success(messageStoreManager.getMessageStore(accountId).operation())
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            logger.error(tag = TAG, throwable = e) { "$LOG_ID Push store unavailable" }
            Outcome.failure(FolderError.AccountNotFound(e))
        }
    }
}
