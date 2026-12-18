package app.smallthings.email.compat.legacy.mailstore.folder

import app.smallthings.email.compat.legacy.mailstore.MessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.mailstore.folder.extension.getFolderType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.android.account.LegacyAccountManager
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderDetailsRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.PartialUpdatableFolderDetails

private const val TAG = "DefaultFolderDetailsRepository"

private const val LOG_ID = "[repository][folder-details]"

class DefaultFolderDetailsRepository(
    private val logger: Logger,
    private val accountManager: LegacyAccountManager,
    private val outboxFolderManager: OutboxFolderManager,
    private val messageStoreManager: MessageStoreManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : FolderDetailsRepository {
    override suspend fun findById(accountId: AccountId, folderId: Long): Outcome<FolderDetails?, FolderError> =
        withContext(ioDispatcher) {
            logger.verbose(TAG) {
                "$LOG_ID finding folder details for account '$accountId' and folder '$folderId'"
            }
            val account = accountManager.observeById(accountId).firstOrNull()
                ?: return@withContext Outcome.failure(
                    FolderError.AccountNotFound(throwable = IllegalStateException("Account not found: $accountId")),
                )

            val messageStore = messageStoreManager.getMessageStore(accountId)
            val outboxFolderId = outboxFolderManager.getOutboxFolderId(accountId)
            logger.verbose(TAG) {
                "$LOG_ID found outbox folder with id '$outboxFolderId' and account id '$accountId'"
            }
            val folderDetails = messageStore.getFolder(folderId) { folder ->
                FolderDetails(
                    folder = Folder(
                        id = folder.id,
                        name = folder.name,
                        type = folder.getFolderType(account, outboxFolderId),
                        isLocalOnly = folder.isLocalOnly,
                    ),
                    isInTopGroup = folder.isInTopGroup,
                    isSyncEnabled = folder.isSyncEnabled,
                    isVisible = folder.isVisible,
                    isNotificationsEnabled = folder.isNotificationsEnabled,
                    isPushEnabled = folder.isPushEnabled,
                )
            }

            logger.verbose(TAG) { "$LOG_ID folder details = $folderDetails" }
            Outcome.success(folderDetails)
        }

    override suspend fun update(accountId: AccountId, folderDetails: FolderDetails): Outcome<Unit, FolderError> =
        write(accountId, folderDetails.folder.id) { updateFolderSettings(folderDetails) }

    override suspend fun update(
        accountId: AccountId,
        partialUpdate: PartialUpdatableFolderDetails,
    ): Outcome<Unit, FolderError> = write(accountId, partialUpdate.folderId) { patchFolderSettings(partialUpdate) }

    private suspend fun write(
        accountId: AccountId,
        folderId: Long,
        applyChange: MessageStore.() -> Unit,
    ): Outcome<Unit, FolderError> = withContext(ioDispatcher) {
        try {
            messageStoreManager.getMessageStore(accountId).applyChange()
            Outcome.success(Unit)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } catch (e: IllegalStateException) {
            logger.error(tag = TAG, throwable = e) { "$LOG_ID Folder $folderId unavailable" }
            Outcome.failure(FolderError.AccountNotFound(throwable = e))
        } catch (e: IllegalArgumentException) {
            val msg = "Invalid folder settings"
            logger.error(tag = TAG, throwable = e) { "$LOG_ID $msg for folder $folderId" }
            Outcome.failure(FolderError.FailedPrecondition(message = msg, throwable = e))
        }
    }
}
