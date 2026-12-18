package app.smallthings.email.feature.mail.folder.api.data.repository

import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.RemoteFolderDetails
import app.smallthings.email.feature.mail.folder.api.data.FolderError

public interface RemoteFolderDetailsRepository {
    /**
     * Returns a list of [FolderDetails] of a [RemoteFolder] for the given [accountId].
     *
     * @param accountId The account identifier.
     */
    public suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolderDetails>, FolderError>

    /** Compact remote identities, in store order. An empty catalog returns an empty list. */
    public suspend fun getPushByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError>
}
