package app.smallthings.email.legacy.ui.compose

import org.koin.dsl.module

val composeModule = module {
    factory { IntentDataMapper() }
}
