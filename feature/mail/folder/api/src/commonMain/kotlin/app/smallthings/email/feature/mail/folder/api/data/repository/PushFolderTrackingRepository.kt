package app.smallthings.email.feature.mail.folder.api.data.repository

import kotlinx.coroutines.flow.Flow
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.data.FolderError

public interface PushFolderTrackingRepository {
    public fun observeEnabled(
        accountId: AccountId,
    ): Flow<Outcome<Boolean, FolderError>>

    public suspend fun isEnabled(accountId: AccountId): Outcome<Boolean, FolderError>

    public suspend fun disable(
        accountId: AccountId,
    ): Outcome<Unit, FolderError>
}
