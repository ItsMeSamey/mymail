package app.smallthings.email.feature.account.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.core.AccountCoreExternalContract
import app.smallthings.email.feature.account.profile.AccountProfile

open class FakeAccountProfileDataSource(
    val profiles: MutableStateFlow<List<AccountProfile>> = MutableStateFlow(emptyList()),
) : AccountCoreExternalContract.AccountProfileLocalDataSource {

    override fun getAll(): Flow<List<AccountProfile>> = profiles

    override fun getById(accountId: AccountId): Flow<AccountProfile?> {
        return profiles.map { list ->
            list.find { it.id == accountId }
        }
    }

    override suspend fun update(accountProfile: AccountProfile) {
        TODO("Not yet implemented")
    }
}
