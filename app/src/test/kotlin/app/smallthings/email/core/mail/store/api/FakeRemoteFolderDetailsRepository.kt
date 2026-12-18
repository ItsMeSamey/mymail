package app.smallthings.email.compat.legacy.mailstore

import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.components.core.outcome.fold
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.RemoteFolderDetails
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderDetailsRepository

internal class FakeRemoteFolderDetailsRepository(
    var outcome: Outcome<List<RemoteFolderDetails>, FolderError> = Outcome.Companion.success(emptyList()),
) : RemoteFolderDetailsRepository {
    override suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolderDetails>, FolderError> =
        outcome

    var beforePushResult: suspend () -> Unit = {}
    override suspend fun getPushByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError> {
        val snapshot = outcome
        beforePushResult()
        return snapshot.fold(
            onSuccess = { rows -> Outcome.success(rows.filter { it.isPushEnabled }.map { it.folder }) },
            onFailure = { error -> Outcome.failure(error) },
        )
    }
}
