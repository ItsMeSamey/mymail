package app.smallthings.email.compat.legacy.mailstore

import app.smallthings.email.compat.legacy.mailstore.folder.extension.getFolderType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderQueryRepository

private const val TAG = "DefaultFolderQueryRepository"

private const val LOG_ID = "[repository][folder-query]"

class DefaultFolderQueryRepository(
    private val logger: Logger,
    private val accountManager: LegacyAccountManager,
    private val messageStoreManager: MessageStoreManager,
    private val outboxFolderManager: OutboxFolderManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : FolderQueryRepository {
    private suspend fun getAccountById(accountId: AccountId): LegacyAccount? =
        accountManager.observeById(accountId).firstOrNull()

    override suspend fun findById(
        accountId: AccountId,
        folderId: Long,
    ): Outcome<Folder?, FolderError> = withContext(ioDispatcher) {
        logger.verbose(TAG) { "$LOG_ID getting folder by id '$folderId' from account '$accountId'" }
        val account = getAccountById(accountId)
            ?: error("Account not found: $accountId")
        val messageStore = messageStoreManager.getMessageStore(accountId)
        val outboxFolderId = outboxFolderManager.getOutboxFolderId(accountId)
        logger.verbose(TAG) { "$LOG_ID found outbox folder id '$outboxFolderId' for account '$accountId'" }
        val folder = messageStore.getFolder(folderId) { folder ->
            Folder(
                id = folder.id,
                name = folder.name,
                type = folder.getFolderType(account, outboxFolderId),
                isLocalOnly = folder.isLocalOnly,
            )
        }
        logger.verbose(TAG) { "$LOG_ID found folder: $folder" }

        Outcome.success(folder)
    }

    override suspend fun findFolderServerIdById(
        accountId: AccountId,
        folderId: Long,
    ): Outcome<FolderServerId?, FolderError> = withContext(ioDispatcher) {
        logger.verbose(TAG) { "$LOG_ID getting folder server_id by id '$folderId' from account '$accountId'" }
        val messageStore = messageStoreManager.getMessageStore(accountId)
        val serverId = messageStore.getFolder(folderId) { folder ->
            folder.serverId?.let(::FolderServerId)
        }
        logger.verbose(TAG) { "$LOG_ID found folder server_id: '${serverId?.serverId}'" }

        Outcome.success(serverId)
    }

    override suspend fun findIdByServerId(
        accountId: AccountId,
        folderServerId: FolderServerId,
    ): Outcome<Long?, FolderError> = withContext(ioDispatcher) {
        logger.verbose(TAG) { "$LOG_ID getting folder id by server_id '$folderServerId' from account '$accountId'" }
        val messageStore = messageStoreManager.getMessageStore(accountId)
        val folderId = messageStore.getFolderId(folderServerId.serverId)
        logger.verbose(TAG) { "$LOG_ID found folder id: '${folderId}'" }

        Outcome.success(folderId)
    }

    override suspend fun isPresent(
        accountId: AccountId,
        folderId: Long,
    ): Boolean = withContext(ioDispatcher) {
        val messageStore = messageStoreManager.getMessageStore(accountId)
        messageStore.getFolder(folderId) { true } ?: false
    }
}
