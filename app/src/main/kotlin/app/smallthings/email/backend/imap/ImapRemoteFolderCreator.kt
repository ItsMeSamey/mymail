package app.smallthings.email.backend.imap

import app.smallthings.email.legacy.backend.imap.ImapBackend
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.backend.api.folder.RegularFolderCreation
import app.smallthings.email.backend.api.folder.RemoteFolderCreationOutcome
import app.smallthings.email.backend.api.folder.RemoteFolderCreator
import app.smallthings.email.core.common.exception.MessagingException
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.account.AccountId

private const val TAG = "ImapRemoteFolderCreator"

class ImapRemoteFolderCreator(
    private val logger: Logger,
    private val imapStore: ImapStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val ownsStoreForRegularCreation: Boolean = false,
) : RemoteFolderCreator {
    override suspend fun create(
        folderServerId: FolderServerId,
        mustCreate: Boolean,
        folderType: FolderType,
    ): Outcome<RemoteFolderCreationOutcome.Success, RemoteFolderCreationOutcome.Error> = withContext(ioDispatcher) {
        try {
            when (createIfMissing(folderServerId, folderType, beforeCreate = null)) {
                RegularFolderCreation.CREATED -> Outcome.success(RemoteFolderCreationOutcome.Success.Created)
                RegularFolderCreation.ALREADY_EXISTS -> if (mustCreate) {
                    Outcome.failure(RemoteFolderCreationOutcome.Error.AlreadyExists)
                } else {
                    Outcome.success(RemoteFolderCreationOutcome.Success.AlreadyExists)
                }
                RegularFolderCreation.REJECTED -> Outcome.failure(
                    RemoteFolderCreationOutcome.Error.FailedToCreateRemoteFolder("Failed to create folder on remote server."),
                )
                RegularFolderCreation.UNSUPPORTED -> Outcome.failure(RemoteFolderCreationOutcome.Error.NotSupportedOperation)
            }
        } catch (e: MessagingException) {
            logger.error(tag = TAG, throwable = e) {
                "Failed to create remote folder '${folderServerId.serverId}'"
            }
            Outcome.failure(
                RemoteFolderCreationOutcome.Error.FailedToCreateRemoteFolder(e.message ?: "Unhandled exception. Please check the logs."),
            )
        }
    }

    override suspend fun createRegular(folderServerId: FolderServerId, beforeCreate: () -> Unit): RegularFolderCreation =
        withContext(ioDispatcher) {
            try {
                createIfMissing(folderServerId, FolderType.REGULAR, beforeCreate)
            } finally {
                if (ownsStoreForRegularCreation) imapStore.closeAllConnections()
            }
        }

    private fun createIfMissing(
        folderServerId: FolderServerId, folderType: FolderType, beforeCreate: (() -> Unit)?,
    ): RegularFolderCreation {
        val folder = imapStore.getFolder(name = folderServerId.serverId)
        return try {
            if (folder.exists()) return RegularFolderCreation.ALREADY_EXISTS
            val created = if (beforeCreate == null) folder.create(folderType) else folder.create(folderType, beforeCreate)
            if (created) RegularFolderCreation.CREATED else RegularFolderCreation.REJECTED
        } finally {
            folder.close()
        }
    }
}

interface ImapRemoteFolderCreatorFactory : RemoteFolderCreator.Factory

class DefaultImapRemoteFolderCreatorFactory(
    private val logger: Logger,
    private val backendFactory: BackendFactory,
) : ImapRemoteFolderCreatorFactory {
    override suspend fun create(accountId: AccountId): RemoteFolderCreator {
        val backend = backendFactory.createBackend(accountId) as ImapBackend
        return ImapRemoteFolderCreator(
            logger = logger,
            imapStore = backend.imapStore,
            ioDispatcher = Dispatchers.IO,
            ownsStoreForRegularCreation = true,
        )
    }
}
