package app.smallthings.email.feature.mail.folder.api.data.repository

import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.data.FolderError

public interface RemoteFolderQueryRepository {
    /**
     * Returns a list of [RemoteFolder]s for the given [accountId].
     *
     * @param accountId The account identifier.
     * @throws MessagingException if there's a problem accessing the folders.
     */
    public suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError>
}
