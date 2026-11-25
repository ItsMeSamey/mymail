package app.smallthings.email.compat.feature.account.common

import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.core.common.coreCommonModule
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module

val featureAccountCommonModule: Module = module {
    includes(coreCommonModule)

    single {
        InMemoryAccountStateRepository()
    }.bind(AccountDomainContract.AccountStateRepository::class)
}
