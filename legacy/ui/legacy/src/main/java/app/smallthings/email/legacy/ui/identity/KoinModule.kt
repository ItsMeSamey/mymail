package app.smallthings.email.legacy.ui.identity

import org.koin.dsl.module

val identityUiModule = module {
    factory { IdentityFormatter() }
}
