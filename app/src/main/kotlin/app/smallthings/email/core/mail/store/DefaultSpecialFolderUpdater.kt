package app.smallthings.email.legacy.mailstore

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.components.core.outcome.handleAsync
import app.smallthings.email.core.android.account.BoundAccount
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.LegacyAccountNotFoundException
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Protocols
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.SpecialFolderSelection
import app.smallthings.email.feature.mail.folder.api.SpecialFolderUpdater
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderDetailsRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.PartialUpdatableFolderDetails
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository

private const val TAG = "DefaultSpecialFolderUpdater"

/**
 * Updates special folders in [LegacyAccount] if they are marked as [SpecialFolderSelection.AUTOMATIC] or if they
 * are marked as [SpecialFolderSelection.MANUAL] but have been deleted from the server.
 */
// TODO: Find a better way to deal with local-only special folders
@Suppress("TooManyFunctions")
class DefaultSpecialFolderUpdater(
    private val accountManager: LegacyAccountManager,
    private val remoteFolderQueryRepository: RemoteFolderQueryRepository,
    private val folderDetailsRepository: FolderDetailsRepository,
    private val specialFolderSelectionStrategy: SpecialFolderSelectionStrategy,
    private val accountId: AccountId,
    private val coroutineScope: CoroutineScope,
    private val logger: Logger,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : SpecialFolderUpdater {

    override fun updateSpecialFolders() {
        coroutineScope.launch(ioDispatcher) {
            updateSpecialFoldersSynchronous()
        }
    }

    override fun updateSpecialFoldersSync() {
        runBlocking(ioDispatcher) {
            updateSpecialFoldersSynchronous()
        }
    }

    private suspend fun updateSpecialFoldersSynchronous() {
        val binding = requireBinding()
        var account = binding.account
        remoteFolderQueryRepository.getAllByAccountId(accountId).handleAsync(
            onSuccess = { folders ->
                if (!binding.isCurrent()) return@handleAsync
                account = updateInbox(account, folders)

                if (!account.isPop3()) {
                    for (type in SELECTABLE_FOLDER_TYPES) {
                        account = updateSpecialFolderSynchronous(account, type, folders)
                    }
                }

                account = removeImportedSpecialFoldersData(account)

                saveSpecialFolderChanges(binding, account, preserveConcurrentChanges = true)
            },
            onFailure = { error ->
                logger.error(TAG) { "Failed to update special folders. Folder error: $error" }
                when (val throwable = error.throwable) {
                    null -> error("Unknown error while loading folders. Error: $error")
                    else -> throw throwable
                }
            },
        )
    }

    private suspend fun updateInbox(account: LegacyAccount, folders: List<RemoteFolder>): LegacyAccount {
        val oldInboxId = account.inboxFolderId
        val newInboxId = folders.firstOrNull { it.type == FolderType.INBOX }?.id
        if (newInboxId == oldInboxId) return account

        val updated = account.copy(inboxFolderId = newInboxId)

        if (newInboxId != null) {
            val partialUpdate = PartialUpdatableFolderDetails(
                folderId = newInboxId,
                visible = true,
                syncEnabled = true,
                notificationsEnabled = true,
            )
            folderDetailsRepository.update(accountId, partialUpdate)
        }

        return updated
    }

    private suspend fun updateSpecialFolderSynchronous(
        account: LegacyAccount,
        type: FolderType,
        folders: List<RemoteFolder>,
    ): LegacyAccount {
        val assignment = account.specialFolderAssignment(type)
        val selection = assignment.selection
        val manualChoices = SELECTABLE_FOLDER_TYPES.filter { it != type }.map(account::specialFolderAssignment)
            .filter { it.selection == SpecialFolderSelection.MANUAL }
        val reservedIds = manualChoices.mapNotNull { it.folderId }
        val reservedServerIds = manualChoices.mapNotNull { it.importedServerId }
        fun availableForAutomatic(folder: RemoteFolder) = folder.id !in reservedIds && folder.serverId !in reservedServerIds

        val importedServerId = assignment.importedServerId
        if (importedServerId != null) {
            val folder = folders.firstOrNull { it.serverId == importedServerId }
            if (folder != null && (selection == SpecialFolderSelection.MANUAL || availableForAutomatic(folder))) {
                return setSpecialFolderSynchronous(account, type, folder.id, selection)
            }
        }

        fun automaticFolder() = specialFolderSelectionStrategy.selectSpecialFolder(folders.filter(::availableForAutomatic), type)

        return when (selection) {
            SpecialFolderSelection.AUTOMATIC -> {
                val specialFolder = automaticFolder()
                setSpecialFolderSynchronous(account, type, specialFolder?.id, SpecialFolderSelection.AUTOMATIC)
            }

            SpecialFolderSelection.MANUAL -> {
                val selectedId = assignment.folderId
                if (selectedId != null && folders.none { it.id == selectedId }) {
                    val specialFolder = automaticFolder()
                    setSpecialFolderSynchronous(account, type, specialFolder?.id, SpecialFolderSelection.AUTOMATIC)
                } else {
                    account
                }
            }
        }
    }

    override fun setSpecialFolder(type: FolderType, folderId: Long?, selection: SpecialFolderSelection) {
        val binding = accountManager.bindAccount(accountId) ?: return
        coroutineScope.launch(ioDispatcher) {
            if (!binding.isCurrent()) return@launch
            val account = binding.account
            val updatedAccount = setSpecialFolderSynchronous(account, type, folderId, selection)
            if (updatedAccount != account) {
                saveSpecialFolderChanges(binding, updatedAccount)
            }
        }
    }

    override suspend fun setSpecialFolderAndAwait(type: FolderType, folderId: Long?, selection: SpecialFolderSelection) {
        val binding = requireBinding()
        withContext(ioDispatcher) {
            if (folderId != null) {
                when (val folders = remoteFolderQueryRepository.getAllByAccountId(accountId)) {
                    is Outcome.Success -> if (folders.data.none { it.id == folderId }) {
                        throw MessagingException("The selected folder is no longer available")
                    }
                    is Outcome.Failure -> throwFolderSaveFailure(folders.error)
                }
                if (!binding.isCurrent()) throw LegacyAccountNotFoundException(accountId)
                val visibility = makeFolderVisible(folderId)
                if (visibility is Outcome.Failure) throwFolderSaveFailure(visibility.error)
            }
            binding.updateSync { latestAccount ->
                latestAccount.withSpecialFolderAssignment(type, SpecialFolderAssignment(folderId, selection))
            } ?: throw LegacyAccountNotFoundException(accountId)
        }
    }

    private suspend fun setSpecialFolderSynchronous(
        account: LegacyAccount,
        type: FolderType,
        folderId: Long?,
        selection: SpecialFolderSelection,
    ): LegacyAccount {
        val previous = account.specialFolderAssignment(type)
        val assignment = SpecialFolderAssignment(folderId, selection)
        if (previous == assignment) return account
        if (folderId != null && (folderId != previous.folderId || selection != previous.selection)) {
            makeFolderVisible(folderId)
        }
        return account.withSpecialFolderAssignment(type, assignment)
    }

    private suspend fun makeFolderVisible(folderId: Long): Outcome<Unit, FolderError> =
        folderDetailsRepository.update(accountId, PartialUpdatableFolderDetails(folderId = folderId, visible = true))

    private fun throwFolderSaveFailure(error: FolderError): Nothing {
        val cause = error.throwable
        if (cause is CancellationException) throw cause
        if (error is FolderError.AccountNotFound) throw LegacyAccountNotFoundException(accountId)
        throw MessagingException(cause?.message ?: "Unable to save the selected folder", cause)
    }

    private fun removeImportedSpecialFoldersData(account: LegacyAccount) = account.copy(
        importedArchiveFolder = null,
        importedDraftsFolder = null,
        importedSentFolder = null,
        importedSpamFolder = null,
        importedTrashFolder = null,
    )

    private fun requireBinding(): BoundAccount =
        accountManager.bindAccount(accountId) ?: throw LegacyAccountNotFoundException(accountId)

    /**
     * Copies the folder changes made since [binding] onto the latest account from the same lifetime.
     */
    private fun saveSpecialFolderChanges(
        binding: BoundAccount,
        updatedAccount: LegacyAccount,
        preserveConcurrentChanges: Boolean = false,
    ) {
        val originalAccount = binding.account
        binding.updateSync { latestAccount ->
            SPECIAL_FOLDER_FIELDS.fold(latestAccount) { account, field ->
                field.copyIfChanged(updatedAccount, originalAccount, account, preserveConcurrentChanges)
            }
        }
    }

    private fun LegacyAccount.isPop3() = incomingServerSettings.type == Protocols.POP3

    class Factory(
        private val accountManager: LegacyAccountManager,
        private val remoteFolderQueryRepository: RemoteFolderQueryRepository,
        private val folderDetailsRepository: FolderDetailsRepository,
        private val specialFolderSelectionStrategy: SpecialFolderSelectionStrategy,
        private val coroutineScope: CoroutineScope,
        private val logger: Logger,
        private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : SpecialFolderUpdater.Factory {
        override fun create(accountId: AccountId): SpecialFolderUpdater = DefaultSpecialFolderUpdater(
            accountManager = accountManager,
            remoteFolderQueryRepository = remoteFolderQueryRepository,
            folderDetailsRepository = folderDetailsRepository,
            specialFolderSelectionStrategy = specialFolderSelectionStrategy,
            accountId = accountId,
            coroutineScope = coroutineScope,
            logger = logger,
            ioDispatcher = ioDispatcher,
        )
    }
}

/**
 * A setting of [LegacyAccount] that can be copied from one account to another.
 */
private class AccountField<T>(
    private val get: (LegacyAccount) -> T,
    private val set: LegacyAccount.(T) -> LegacyAccount,
) {
    /** Copies a changed setting and can preserve a more recent setting on the account. */
    fun copyIfChanged(
        from: LegacyAccount,
        original: LegacyAccount,
        to: LegacyAccount,
        preserveConcurrentChanges: Boolean,
    ): LegacyAccount {
        val value = get(from)
        val previous = get(original)
        return if (value != previous && (!preserveConcurrentChanges || get(to) == previous)) to.set(value) else to
    }
}

private val SELECTABLE_FOLDER_TYPES = listOf(
    FolderType.ARCHIVE, FolderType.DRAFTS, FolderType.SENT, FolderType.SPAM, FolderType.TRASH,
)

// Compare the imported server ID together with the resolved ID and selection mode when merging a refresh.
private val SPECIAL_FOLDER_FIELDS: List<AccountField<*>> = listOf(
    AccountField({ it.inboxFolderId }) { copy(inboxFolderId = it) },
) + SELECTABLE_FOLDER_TYPES.map { type ->
    AccountField({ it.specialFolderAssignment(type) }) { withSpecialFolderAssignment(type, it) }
}
