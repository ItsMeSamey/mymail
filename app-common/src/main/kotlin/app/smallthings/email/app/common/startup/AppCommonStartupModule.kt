package app.smallthings.email.app.common.startup

import org.koin.core.module.Module
import org.koin.dsl.module

val appCommonStartupModule: Module = module {
    single<StartupRouter> { DefaultStartupRouter(get(), get()) }
}
