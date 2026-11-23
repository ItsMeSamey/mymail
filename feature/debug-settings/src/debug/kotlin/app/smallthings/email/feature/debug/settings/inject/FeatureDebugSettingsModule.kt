package app.smallthings.email.feature.debug.settings.inject

import app.smallthings.email.feature.debug.settings.featureflag.DebugFeatureFlagSectionViewModel
import app.smallthings.email.feature.debug.settings.navigation.DefaultSecretDebugSettingsNavigation
import app.smallthings.email.feature.debug.settings.navigation.SecretDebugSettingsNavigation
import app.smallthings.email.feature.debug.settings.notification.DebugNotificationSectionViewModel
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val featureDebugSettingsModule = module {
    single<SecretDebugSettingsNavigation> { DefaultSecretDebugSettingsNavigation() }
    viewModel {
        DebugNotificationSectionViewModel(
            stringsResourceManager = get(),
            accountProfileRepository = get(),
            notificationSender = get(),
            inAppNotificationStream = get(),
            notificationIconResourceProvider = get(),
        )
    }
    viewModel {
        DebugFeatureFlagSectionViewModel(
            bundleDefaults = get(),
            runtimeProvider = get(),
        )
    }
}
