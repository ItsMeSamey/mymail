package app.smallthings.email.feature.mail.message.list.internal.fakes

import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.RemoteFolder
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.RemoteFolderQueryRepository

class FakeRemoteFolderQueryRepository(
    private val remoteFolders: Map<AccountId, List<RemoteFolder>> = emptyMap(),
    private val exception: Exception? = null,
) : RemoteFolderQueryRepository {
    override suspend fun getAllByAccountId(accountId: AccountId): Outcome<List<RemoteFolder>, FolderError> =
        when (exception) {
            null -> Outcome.success(remoteFolders[accountId].orEmpty())

            is MessagingException -> Outcome.failure(
                FolderError.FailedToQueryDatabase(message = exception.message ?: "", throwable = exception),
            )

            else -> throw exception
        }
}
