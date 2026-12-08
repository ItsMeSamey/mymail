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
import app.smallthings.email.backend.AccountFolderPlan
import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.backend.ProviderRole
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
        remoteFolderQueryRepository.getAllByAccountId(accountId).handleAsync(
            onSuccess = { folders -> refreshAssignments(binding, folders) },
            onFailure = { error ->
                logger.error(TAG) { "Failed to update special folders. Folder error: $error" }
                when (val throwable = error.throwable) {
                    null -> error("Unknown error while loading folders. Error: $error")
                    else -> throw throwable
                }
            },
        )
    }

    private suspend fun refreshAssignments(binding: BoundAccount, folders: List<RemoteFolder>) {
        val original = binding.account
        var snapshot = accountManager.findById(accountId) ?: return
        while (binding.isCurrent()) {
            val plan = planForRefresh(folders, original, snapshot)
            var updated = if (snapshot.inboxFolderId == original.inboxFolderId) {
                updateInbox(snapshot, plan.inbox)
            } else {
                snapshot
            }
            if (!snapshot.isPop3()) {
                for ((type, assignment) in plan.choices) {
                    if (snapshot.specialFolderAssignment(type) == original.specialFolderAssignment(type)) {
                        updated = setSpecialFolderSynchronous(updated, type, assignment.folderId, assignment.selection)
                    }
                }
            }
            updated = removeImportedSpecialFoldersData(updated)

            var retry: LegacyAccount? = null
            binding.updateSync { latest ->
                if (snapshot !== latest && SPECIAL_FOLDER_FIELDS.any { it.changed(snapshot, latest) }) {
                    // A choice changed during folder I/O. Reuse the catalog with its current reservations.
                    retry = latest
                    latest
                } else {
                    SPECIAL_FOLDER_FIELDS.fold(latest) { account, field ->
                        field.copyIfChanged(updated, original, account)
                    }
                }
            }
            snapshot = retry ?: return
        }
    }

    private fun planForRefresh(folders: List<RemoteFolder>, original: LegacyAccount, current: LegacyAccount): AccountFolderPlan {
        // The writer preserves a manual import received after the query began. Its old local ID
        // stays reserved even when the catalog can now resolve the imported server name.
        val pending = if (current === original) emptyList() else ProviderRole.selectable.mapNotNull { role ->
            val saved = current.specialFolderAssignment(role.type)
            saved.takeIf { it.selection == SpecialFolderSelection.MANUAL && it.importedServerId != null &&
                it.folderId != null && it != original.specialFolderAssignment(role.type) }
        }
        if (pending.isEmpty()) return FolderRoleBackend.reconcile(folders, current::specialFolderAssignment)

        fun isReserved(folder: RemoteFolder) = pending.any { it.folderId == folder.id || it.importedServerId == folder.serverId }
        // Keep real IDs, names and Inbox intact for manual and imported lookups. Suppress only
        // automatic nominations for a reserved row, including an automatic imported name.
        val candidates = folders.map { folder ->
            if (isReserved(folder) && folder.type != FolderType.INBOX) folder.copy(type = FolderType.REGULAR) else folder
        }
        return FolderRoleBackend.reconcile(candidates) { type ->
            val saved = current.specialFolderAssignment(type)
            if (saved.selection == SpecialFolderSelection.AUTOMATIC && saved.importedServerId != null &&
                folders.firstOrNull { it.serverId == saved.importedServerId }?.let(::isReserved) == true) {
                saved.copy(importedServerId = null)
            } else saved
        }
    }

    private suspend fun updateInbox(account: LegacyAccount, newInboxId: Long?): LegacyAccount {
        val oldInboxId = account.inboxFolderId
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

    override fun setSpecialFolder(type: FolderType, folderId: Long?, selection: SpecialFolderSelection) {
        val binding = accountManager.bindAccount(accountId) ?: return
        coroutineScope.launch(ioDispatcher) {
            if (!binding.isCurrent()) return@launch
            val account = binding.account
            val updatedAccount = setSpecialFolderSynchronous(account, type, folderId, selection)
            if (updatedAccount != account) {
                binding.updateSync { latest -> latest.withSpecialFolderAssignment(type, updatedAccount.specialFolderAssignment(type)) }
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

    private fun LegacyAccount.isPop3() = incomingServerSettings.type == Protocols.POP3

    class Factory(
        private val accountManager: LegacyAccountManager,
        private val remoteFolderQueryRepository: RemoteFolderQueryRepository,
        private val folderDetailsRepository: FolderDetailsRepository,
        private val coroutineScope: CoroutineScope,
        private val logger: Logger,
        private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : SpecialFolderUpdater.Factory {
        override fun create(accountId: AccountId): SpecialFolderUpdater = DefaultSpecialFolderUpdater(
            accountManager = accountManager,
            remoteFolderQueryRepository = remoteFolderQueryRepository,
            folderDetailsRepository = folderDetailsRepository,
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
    fun changed(before: LegacyAccount, after: LegacyAccount) = get(before) != get(after)

    /** Apply a refresh only to a setting the user has not changed since the catalog was requested. */
    fun copyIfChanged(
        from: LegacyAccount,
        original: LegacyAccount,
        to: LegacyAccount,
    ): LegacyAccount {
        val value = get(from)
        val previous = get(original)
        return if (value != previous && get(to) == previous) to.set(value) else to
    }
}

// Compare the imported server ID together with the resolved ID and selection mode when merging a refresh.
private val SPECIAL_FOLDER_FIELDS: List<AccountField<*>> = listOf(
    AccountField({ it.inboxFolderId }) { copy(inboxFolderId = it) },
) + ProviderRole.selectable.map { role ->
    val type = role.type
    AccountField({ it.specialFolderAssignment(type) }) { withSpecialFolderAssignment(type, it) }
}
