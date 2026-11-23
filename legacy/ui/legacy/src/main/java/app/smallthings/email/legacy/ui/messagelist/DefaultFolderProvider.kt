package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager

/**
 * Decides which folder to display when an account is selected.
 */
class DefaultFolderProvider(
    private val outboxFolderManager: OutboxFolderManager,
    private val accountManager: LegacyAccountManager,
) {
    fun getDefaultFolder(accountId: AccountId): Long {
        val account = accountManager.findById(accountId) ?: error("Account not found")
        // Until the UI can handle the case where no remote folders have been fetched yet, we fall back to the Outbox
        // which should always exist.
        return account.autoExpandFolderId
            ?: account.inboxFolderId
            ?: outboxFolderManager.getOutboxFolderIdSync(accountId).takeIf { it != -1L }
            ?: error("Outbox missing")
    }
}
