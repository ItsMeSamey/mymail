package app.smallthings.email.compat.legacy.mailstore

import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.RemoteFolderDetails
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderDetailsRepository

internal class FakeRemoteFolderDetailsRepository(
    var outcome: Outcome<List<RemoteFolderDetails>, FolderError> = Outcome.Companion.success(emptyList()),
) : RemoteFolderDetailsRepository {
    override suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolderDetails>, FolderError> =
        outcome
}
