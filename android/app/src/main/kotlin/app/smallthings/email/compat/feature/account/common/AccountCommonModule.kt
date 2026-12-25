package app.smallthings.email.compat.feature.account.common

import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.core.common.coreCommonModule
import app.smallthings.email.feature.account.AccountId
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module

val featureAccountCommonModule: Module = module {
    includes(coreCommonModule)

    single {
        InMemoryAccountStateRepository()
    }.bind(AccountDomainContract.AccountStateRepository::class)
}

interface AccountCommonExternalContract {

    fun interface AccountStateLoader {
        suspend fun loadAccountState(accountId: AccountId): AccountState?
    }
}
