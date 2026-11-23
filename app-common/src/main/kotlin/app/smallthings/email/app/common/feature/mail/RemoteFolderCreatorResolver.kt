package app.smallthings.email.app.common.feature.mail

import kotlinx.coroutines.flow.firstOrNull
import app.smallthings.email.backend.api.folder.RemoteFolderCreator
import app.smallthings.email.backend.imap.ImapRemoteFolderCreatorFactory
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.feature.account.AccountId

/**
 * Resolves the correct [RemoteFolderCreator] implementation based on the account's incoming server type.
 */
class RemoteFolderCreatorResolver(
    private val accountManager: LegacyAccountManager,
    private val imapFactory: ImapRemoteFolderCreatorFactory,
) : RemoteFolderCreator.Factory {
    override suspend fun create(accountId: AccountId): RemoteFolderCreator {
        val account = accountManager.observeById(accountId).firstOrNull()
            ?: error("Account not found: $accountId")

        return when (account.incomingServerSettings.type) {
            Protocols.IMAP -> imapFactory.create(accountId)
            else -> NoOpRemoteFolderCreator
        }
    }
}
