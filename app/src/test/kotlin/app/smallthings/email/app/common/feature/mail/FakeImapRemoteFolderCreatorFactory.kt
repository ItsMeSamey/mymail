package app.smallthings.email.app.common.feature.mail

import app.smallthings.email.backend.api.folder.RemoteFolderCreationOutcome
import app.smallthings.email.backend.api.folder.RemoteFolderCreator
import app.smallthings.email.backend.imap.ImapRemoteFolderCreatorFactory
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.account.AccountId

class FakeImapRemoteFolderCreatorFactory : ImapRemoteFolderCreatorFactory {

    var lastAccountId: AccountId? = null

    override suspend fun create(accountId: AccountId): RemoteFolderCreator {
        lastAccountId = accountId

        return object : RemoteFolderCreator {
            override suspend fun create(
                folderServerId: app.smallthings.email.feature.mail.folder.api.FolderServerId,
                mustCreate: Boolean,
                folderType: app.smallthings.email.feature.mail.folder.FolderType,
            ) = Outcome.success(RemoteFolderCreationOutcome.Success.AlreadyExists)
        }
    }
}
