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
import app.smallthings.email.backend.FolderRoleBackend.Direct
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
            updateSpecialFoldersSynchronous(requireBinding(), required = false)
        }
    }

    override fun updateSpecialFoldersSync() {
        runBlocking(ioDispatcher) {
            updateSpecialFoldersSynchronous(requireBinding(), required = true)
        }
    }

    override fun beginFolderRefresh(): suspend () -> Unit {
        val binding = requireBinding()
        return {
            withContext(ioDispatcher) {
                if (binding.isCurrent()) updateSpecialFoldersSynchronous(binding, required = true)
            }
        }
    }

    private suspend fun updateSpecialFoldersSynchronous(binding: BoundAccount, required: Boolean) {
        remoteFolderQueryRepository.getAllByAccountId(accountId).handleAsync(
            onSuccess = { folders -> refreshAssignments(binding, folders, required) },
            onFailure = { error ->
                logger.error(TAG) { "Failed to update special folders. Folder error: $error" }
                when (val throwable = error.throwable) {
                    null -> error("Unknown error while loading folders. Error: $error")
                    else -> throw throwable
                }
            },
        )
    }

    private suspend fun refreshAssignments(binding: BoundAccount, folders: List<RemoteFolder>, required: Boolean) {
        val original = binding.account
        var snapshot = accountManager.findById(accountId) ?: return
        while (binding.isCurrent()) {
            val plan = FolderRoleBackend.reconcile(folders, original, snapshot, snapshot.isPop3())
            for (i in 12 until plan.effects.size) {
                val action = plan.effects[i]
                if (action == 0) break
                if (!binding.isCurrent()) return
                val id = if (action == -1) plan.inbox else plan.choices[action - 1].folderId
                if (!makeFolderVisible(checkNotNull(id), required, inbox = action == -1)) return
            }

            var retry: LegacyAccount? = null
            binding.updateSync { latest ->
                if (latest !== snapshot && (latest.inboxFolderId != snapshot.inboxFolderId ||
                    latest.isPop3() != snapshot.isPop3() || FolderRoleBackend.selectable.any {
                        latest.specialFolderAssignment(it) != snapshot.specialFolderAssignment(it)
                    })
                ) {
                    // A choice changed during visibility I/O. Re-plan with its current reservations.
                    retry = latest
                    latest
                } else if (plan.dirty) latest.publish(plan) else latest
            }
            snapshot = retry ?: return
        }
    }

    // One copy of the latest account, retaining all unrelated changes.
    private fun LegacyAccount.publish(plan: AccountFolderPlan): LegacyAccount {
        val (archive, drafts, sent, spam, trash) = plan.choices
        return copy(
            inboxFolderId = plan.inbox,
            archiveFolderId = archive.folderId, archiveFolderSelection = archive.selection, importedArchiveFolder = archive.importedServerId,
            draftsFolderId = drafts.folderId, draftsFolderSelection = drafts.selection, importedDraftsFolder = drafts.importedServerId,
            sentFolderId = sent.folderId, sentFolderSelection = sent.selection, importedSentFolder = sent.importedServerId,
            spamFolderId = spam.folderId, spamFolderSelection = spam.selection, importedSpamFolder = spam.importedServerId,
            trashFolderId = trash.folderId, trashFolderSelection = trash.selection, importedTrashFolder = trash.importedServerId,
        )
    }

    override fun setSpecialFolder(type: FolderType, folderId: Long?, selection: SpecialFolderSelection) {
        val binding = accountManager.bindAccount(accountId) ?: return
        coroutineScope.launch(ioDispatcher) {
            if (!binding.isCurrent()) return@launch
            val previous = binding.account.specialFolderAssignment(type)
            val next = SpecialFolderAssignment(folderId, selection)
            when (FolderRoleBackend.direct(previous, next)) {
                Direct.SKIP -> return@launch
                Direct.REVEAL -> if (!makeFolderVisible(checkNotNull(folderId), required = false)) return@launch
                Direct.SAVE -> Unit
            }
            binding.updateSync { latest -> latest.withSpecialFolderAssignment(type, next) }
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
                makeFolderVisible(folderId, required = true)
            }
            binding.updateSync { latestAccount ->
                latestAccount.withSpecialFolderAssignment(type, SpecialFolderAssignment(folderId, selection))
            } ?: throw LegacyAccountNotFoundException(accountId)
        }
    }

    private suspend fun makeFolderVisible(folderId: Long, required: Boolean, inbox: Boolean = false): Boolean {
        val enable = if (inbox) true else null
        val result = folderDetailsRepository.update(accountId, PartialUpdatableFolderDetails(
            folderId = folderId, visible = true, syncEnabled = enable, notificationsEnabled = enable,
        ))
        if (result is Outcome.Success) return true
        if (result is Outcome.Failure && (required || result.error.throwable is CancellationException)) {
            throwFolderSaveFailure(result.error)
        }
        logger.error(TAG) { "Folder visibility update failed; skipping account publication" }
        return false
    }

    private fun throwFolderSaveFailure(error: FolderError): Nothing {
        val cause = error.throwable
        if (cause is CancellationException) throw cause
        if (error is FolderError.AccountNotFound) throw LegacyAccountNotFoundException(accountId)
        throw MessagingException(cause?.message ?: "Unable to save the selected folder", cause)
    }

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
