package app.smallthings.email.legacy.mailstore

import net.thunderbird.components.core.outcome.fold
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
    private lateinit var refreshStart: RefreshStart

    override fun onBeforeFolderListRefresh() {
        val account = getAccountById(accountId)
        refreshStart = RefreshStart(
            isFirstSync = account.inboxFolderId == null,
            folderId = account.autoExpandFolderId,
            importedFolder = account.importedAutoExpandFolder,
        )
    }

    override suspend fun onAfterFolderListRefresh() {
        val start = refreshStart
        val account = getAccountById(accountId)
        if (!start.matchesSelection(account)) return
        val updatedAccount = checkAutoExpandFolder(account, start.isFirstSync).copy(importedAutoExpandFolder = null)
        saveAutoExpandFolder(start, updatedAccount)
    }

    private suspend fun checkAutoExpandFolder(account: LegacyAccount, isFirstSync: Boolean): LegacyAccount {
        var updated = account

        updated.importedAutoExpandFolder?.let { folderName ->
            if (folderName.isEmpty()) {
                updated = updated.copy(autoExpandFolderId = null)
            } else {
                val folderId = folderQueryRepository.findIdByServerId(accountId, FolderServerId(folderName))
                    .fold(
                        onSuccess = { it },
                        onFailure = { error ->
                            when (val throwable = error.throwable) {
                                null -> null
                                else -> throw throwable
                            }
                        },
                    )
                updated = updated.copy(autoExpandFolderId = folderId)
            }
            return updated
        }

        updated.autoExpandFolderId?.let { autoExpandFolderId ->
            if (!folderQueryRepository.isPresent(accountId, autoExpandFolderId)) {
                updated = updated.copy(autoExpandFolderId = null)
            }
        }

        if (isFirstSync && updated.autoExpandFolderId == null) {
            updated = updated.copy(autoExpandFolderId = updated.inboxFolderId)
        }

        return updated
    }

    private fun getAccountById(id: AccountId): LegacyAccount {
        return accountManager.findById(id)
            ?: error("Account not found with ID: $id")
    }

    private fun saveAutoExpandFolder(start: RefreshStart, updatedAccount: LegacyAccount) {
        accountManager.updateSync(accountId) { latestAccount ->
            // Folder lookups can suspend while the user changes the selection.
            if (!start.matchesSelection(latestAccount)) return@updateSync latestAccount

            latestAccount.copy(
                autoExpandFolderId = updatedAccount.autoExpandFolderId,
                importedAutoExpandFolder = updatedAccount.importedAutoExpandFolder,
            )
        }
    }

    private data class RefreshStart(val isFirstSync: Boolean, val folderId: Long?, val importedFolder: String?) {
        fun matchesSelection(account: LegacyAccount): Boolean =
            folderId == account.autoExpandFolderId && importedFolder == account.importedAutoExpandFolder
    }
}
