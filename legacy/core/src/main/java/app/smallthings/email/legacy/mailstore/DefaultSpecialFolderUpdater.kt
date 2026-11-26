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
        val originalAccount = getAccountById(accountId)
        var account: LegacyAccount = originalAccount
        remoteFolderQueryRepository.getAllByAccountId(accountId).handleAsync(
            onSuccess = { folders ->
                account = updateInbox(account, folders)

                if (!account.isPop3()) {
                    account = updateSpecialFolderSynchronous(account, FolderType.ARCHIVE, folders)
                    account = updateSpecialFolderSynchronous(account, FolderType.DRAFTS, folders)
                    account = updateSpecialFolderSynchronous(account, FolderType.SENT, folders)
                    account = updateSpecialFolderSynchronous(account, FolderType.SPAM, folders)
                    account = updateSpecialFolderSynchronous(account, FolderType.TRASH, folders)
                }

                account = removeImportedSpecialFoldersData(account)

                saveSpecialFolderChanges(originalAccount, account, preserveConcurrentChanges = true)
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
        val selection = getSpecialFolderSelection(account, type)
        val manualRoles = listOf(FolderType.ARCHIVE, FolderType.DRAFTS, FolderType.SENT, FolderType.SPAM, FolderType.TRASH)
            .filter { it != type && getSpecialFolderSelection(account, it) == SpecialFolderSelection.MANUAL }
        val reservedIds = manualRoles.mapNotNull { getSpecialFolderId(account, it) }
        val reservedServerIds = manualRoles.mapNotNull { getImportedSpecialFolderServerId(account, it) }
        fun availableForAutomatic(folder: RemoteFolder) = folder.id !in reservedIds && folder.serverId !in reservedServerIds

        val importedServerId = getImportedSpecialFolderServerId(account, type)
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
                val selectedId = getSpecialFolderId(account, type)
                if (selectedId != null && folders.none { it.id == selectedId }) {
                    val specialFolder = automaticFolder()
                    setSpecialFolderSynchronous(account, type, specialFolder?.id, SpecialFolderSelection.AUTOMATIC)
                } else {
                    account
                }
            }
        }
    }

    private fun getSpecialFolderSelection(account: LegacyAccount, type: FolderType) = when (type) {
        FolderType.ARCHIVE -> account.archiveFolderSelection
        FolderType.DRAFTS -> account.draftsFolderSelection
        FolderType.SENT -> account.sentFolderSelection
        FolderType.SPAM -> account.spamFolderSelection
        FolderType.TRASH -> account.trashFolderSelection
        else -> throw AssertionError("Unsupported: $type")
    }

    private fun getSpecialFolderId(account: LegacyAccount, type: FolderType): Long? = when (type) {
        FolderType.ARCHIVE -> account.archiveFolderId
        FolderType.DRAFTS -> account.draftsFolderId
        FolderType.SENT -> account.sentFolderId
        FolderType.SPAM -> account.spamFolderId
        FolderType.TRASH -> account.trashFolderId
        else -> throw AssertionError("Unsupported: $type")
    }

    private fun getImportedSpecialFolderServerId(account: LegacyAccount, type: FolderType): String? = when (type) {
        FolderType.ARCHIVE -> account.importedArchiveFolder
        FolderType.DRAFTS -> account.importedDraftsFolder
        FolderType.SENT -> account.importedSentFolder
        FolderType.SPAM -> account.importedSpamFolder
        FolderType.TRASH -> account.importedTrashFolder
        else -> throw AssertionError("Unsupported: $type")
    }

    override fun setSpecialFolder(type: FolderType, folderId: Long?, selection: SpecialFolderSelection) {
        coroutineScope.launch(ioDispatcher) {
            val account = getAccountById(accountId)
            val updatedAccount = setSpecialFolderSynchronous(account, type, folderId, selection)
            if (updatedAccount != account) {
                saveSpecialFolderChanges(account, updatedAccount)
            }
        }
    }

    override suspend fun setSpecialFolderAndAwait(type: FolderType, folderId: Long?, selection: SpecialFolderSelection) {
        withContext(ioDispatcher) {
            if (folderId != null) {
                when (val folders = remoteFolderQueryRepository.getAllByAccountId(accountId)) {
                    is Outcome.Success -> if (folders.data.none { it.id == folderId }) {
                        throw MessagingException("The selected folder is no longer available")
                    }
                    is Outcome.Failure -> throwFolderSaveFailure(folders.error)
                }
                val visibility = makeFolderVisible(folderId)
                if (visibility is Outcome.Failure) throwFolderSaveFailure(visibility.error)
            }
            accountManager.updateSync(accountId) { latestAccount ->
                latestAccount.withSpecialFolder(type, folderId, selection)
            } ?: throw LegacyAccountNotFoundException(accountId)
        }
    }

    private suspend fun setSpecialFolderSynchronous(
        account: LegacyAccount,
        type: FolderType,
        folderId: Long?,
        selection: SpecialFolderSelection,
    ): LegacyAccount {
        if (getSpecialFolderId(account, type) == folderId && getSpecialFolderSelection(account, type) == selection) {
            return account
        }
        val updatedAccount = account.withSpecialFolder(type, folderId, selection)
        if (folderId != null) makeFolderVisible(folderId)
        return updatedAccount
    }

    private fun LegacyAccount.withSpecialFolder(
        type: FolderType,
        folderId: Long?,
        selection: SpecialFolderSelection,
    ): LegacyAccount =
        when (type) {
            FolderType.ARCHIVE -> {
                copy(
                    archiveFolderId = folderId,
                    archiveFolderSelection = selection,
                )
            }

            FolderType.DRAFTS -> {
                copy(
                    draftsFolderId = folderId,
                    draftsFolderSelection = selection,
                )
            }

            FolderType.SENT -> {
                copy(
                    sentFolderId = folderId,
                    sentFolderSelection = selection,
                )
            }

            FolderType.SPAM -> {
                copy(
                    spamFolderId = folderId,
                    spamFolderSelection = selection,
                )
            }

            FolderType.TRASH -> {
                copy(
                    trashFolderId = folderId,
                    trashFolderSelection = selection,
                )
            }

            else -> throw AssertionError("Unsupported: $type")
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

    private fun getAccountById(accountId: AccountId): LegacyAccount {
        return accountManager.findById(accountId) ?: throw LegacyAccountNotFoundException(accountId)
    }

    /**
     * Saves the special folder settings that changed from [originalAccount] to [updatedAccount] onto the latest version
     * of the account.
     *
     * Both were read before querying or creating folders. Copying only what changed keeps changes made in the meantime,
     * e.g. another special folder chosen by the user while this update was running.
     */
    private fun saveSpecialFolderChanges(
        originalAccount: LegacyAccount,
        updatedAccount: LegacyAccount,
        preserveConcurrentChanges: Boolean = false,
    ) {
        accountManager.updateSync(accountId) { latestAccount ->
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

// A folder ID and its selection mode belong together, so they are copied as one setting
private val SPECIAL_FOLDER_FIELDS: List<AccountField<*>> = listOf(
    AccountField({ it.inboxFolderId }) { copy(inboxFolderId = it) },
    AccountField({ it.archiveFolderId to it.archiveFolderSelection }) {
        copy(archiveFolderId = it.first, archiveFolderSelection = it.second)
    },
    AccountField({ it.draftsFolderId to it.draftsFolderSelection }) {
        copy(draftsFolderId = it.first, draftsFolderSelection = it.second)
    },
    AccountField({ it.sentFolderId to it.sentFolderSelection }) {
        copy(sentFolderId = it.first, sentFolderSelection = it.second)
    },
    AccountField({ it.spamFolderId to it.spamFolderSelection }) {
        copy(spamFolderId = it.first, spamFolderSelection = it.second)
    },
    AccountField({ it.trashFolderId to it.trashFolderSelection }) {
        copy(trashFolderId = it.first, trashFolderSelection = it.second)
    },
    AccountField({ it.importedArchiveFolder }) { copy(importedArchiveFolder = it) },
    AccountField({ it.importedDraftsFolder }) { copy(importedDraftsFolder = it) },
    AccountField({ it.importedSentFolder }) { copy(importedSentFolder = it) },
    AccountField({ it.importedSpamFolder }) { copy(importedSpamFolder = it) },
    AccountField({ it.importedTrashFolder }) { copy(importedTrashFolder = it) },
)
