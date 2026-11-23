package app.smallthings.email.feature.debug.settings.inject

import app.smallthings.email.feature.debug.settings.navigation.NoOpSecretDebugSettingsNavigation
import app.smallthings.email.feature.debug.settings.navigation.SecretDebugSettingsNavigation
import org.koin.dsl.module

val featureDebugSettingsModule = module {
    single<SecretDebugSettingsNavigation> { NoOpSecretDebugSettingsNavigation }
}
