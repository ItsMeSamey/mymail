package app.smallthings.email.compat.feature.account.common

import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import app.smallthings.email.core.common.coreCommonModule
import org.koin.core.module.Module
import org.koin.dsl.binds
import org.koin.dsl.module

val featureAccountCommonModule: Module = module {
    includes(coreCommonModule)

    single {
        InMemoryAccountStateRepository()
    }.binds(arrayOf(AccountDomainContract.AccountStateRepository::class, AuthStateStorage::class))
}
