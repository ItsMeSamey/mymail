package app.smallthings.email.feature.account.settings.impl.domain.usecase

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.account.profile.AccountProfileRepository

internal class FakeAccountProfileRepository(
    initialAccountProfile: AccountProfile? = null,
) : AccountProfileRepository {

    private val accountProfileState = MutableStateFlow(initialAccountProfile)
    private val accountProfile: StateFlow<AccountProfile?> = accountProfileState

    override fun getAll(): Flow<List<AccountProfile>> {
        TODO("Not yet implemented")
    }

    override fun getById(id: AccountId): Flow<AccountProfile?> {
        return accountProfile
    }

    override suspend fun update(accountProfile: AccountProfile) {
        accountProfileState.update {
            accountProfile
        }
    }
}
