package app.smallthings.email.feature.account.core

import app.smallthings.email.feature.account.core.data.DefaultAccountProfileRepository
import app.smallthings.email.feature.account.profile.AccountProfileRepository
import org.koin.core.module.Module
import org.koin.dsl.module

val featureAccountCoreModule: Module = module {
    single<AccountProfileRepository> { DefaultAccountProfileRepository(get()) }
}
