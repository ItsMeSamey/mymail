package app.smallthings.email.app.common.account.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.account.profile.AccountProfileRepository

class FakeAccountProfileRepository(
    val profiles: MutableStateFlow<List<AccountProfile>> = MutableStateFlow(emptyList()),
) : AccountProfileRepository {

    override fun getAll(): Flow<List<AccountProfile>> = profiles

    override fun getById(id: AccountId): Flow<AccountProfile?> {
        TODO("Not yet implemented")
    }

    override suspend fun update(accountProfile: AccountProfile) {
        TODO("Not yet implemented")
    }
}
