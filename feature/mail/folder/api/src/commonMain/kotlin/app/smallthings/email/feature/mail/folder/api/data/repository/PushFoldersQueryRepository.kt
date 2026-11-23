package app.smallthings.email.feature.mail.folder.api.data.repository

import kotlinx.coroutines.flow.Flow
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.data.FolderError

public interface PushFoldersQueryRepository {
    /**
     * Returns a [Flow] of [RemoteFolder]s for the given [accountId] that should be used for push.
     *
     * @param accountId The account identifier.
     */
    public fun observeAllByAccountId(accountId: AccountId): Flow<Outcome<List<RemoteFolder>, FolderError>>

    /**
     * Returns a list of [RemoteFolder]s for the given [accountId] that should be used for push.
     *
     * @param accountId The account identifier.
     */
    public suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError>
}
