package app.smallthings.email.legacy.mailstore

import net.thunderbird.components.core.outcome.fold
import app.smallthings.email.backend.FolderRoleBackend
import app.smallthings.email.backend.FolderRoleBackend.Expand
import app.smallthings.email.core.android.account.BoundAccount
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.FolderServerId
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderQueryRepository

/**
 * Update an Account's auto-expand folder after the folder list has been refreshed.
 */
class AutoExpandFolderBackendFoldersRefreshListener(
    private val accountManager: LegacyAccountManager,
    private val accountId: AccountId,
    private val folderQueryRepository: FolderQueryRepository,
) : BackendFoldersRefreshListener {
    override fun onBeforeFolderListRefresh(): suspend () -> Unit {
        val binding = accountManager.bindAccount(accountId) ?: error("Account not found with ID: $accountId")
        return { finish(binding) }
    }

    private suspend fun finish(binding: BoundAccount) {
        val start = binding.account
        val account = accountManager.findById(accountId) ?: return
        if (!binding.isCurrent() || !start.matchesSelection(account)) return
        val imported = start.importedAutoExpandFolder
        val id = start.autoExpandFolderId
        val selected = when (val action = FolderRoleBackend.expand(imported, id, start.inboxFolderId == null)) {
            Expand.CLEAR -> null
            Expand.INBOX -> account.inboxFolderId
            Expand.IMPORT -> folderQueryRepository.findIdByServerId(accountId, FolderServerId(checkNotNull(imported)))
                .fold(onSuccess = { it }, onFailure = { error -> error.throwable?.let { throw it }; null })
            Expand.KEEP_OR_CLEAR, Expand.KEEP_OR_INBOX -> {
                if (folderQueryRepository.isPresent(accountId, checkNotNull(id))) id
                else if (action == Expand.KEEP_OR_INBOX) account.inboxFolderId else null
            }
        }
        binding.updateSync { latest ->
            // Lookups suspend. Never overwrite a newer selection or an unrelated edit.
            if (start.matchesSelection(latest)) latest.copy(autoExpandFolderId = selected, importedAutoExpandFolder = null)
            else latest
        }
    }

    private fun LegacyAccount.matchesSelection(other: LegacyAccount) =
        autoExpandFolderId == other.autoExpandFolderId && importedAutoExpandFolder == other.importedAutoExpandFolder
}
