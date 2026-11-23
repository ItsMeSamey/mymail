package app.smallthings.email.feature.account.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.core.AccountCoreExternalContract.AccountProfileLocalDataSource
import app.smallthings.email.feature.account.profile.AccountProfile
import app.smallthings.email.feature.account.profile.AccountProfileRepository

class DefaultAccountProfileRepository(
    private val localDataSource: AccountProfileLocalDataSource,
) : AccountProfileRepository {

    override fun getAll(): Flow<List<AccountProfile>> {
        return localDataSource.getAll()
            .distinctUntilChanged()
    }

    override fun getById(id: AccountId): Flow<AccountProfile?> {
        return localDataSource.getById(id)
            .distinctUntilChanged()
    }

    override suspend fun update(accountProfile: AccountProfile) {
        localDataSource.update(accountProfile)
    }
}
