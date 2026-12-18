package app.smallthings.email.compat.feature.launcher.di

import app.smallthings.email.compat.feature.account.edit.featureAccountEditModule
import app.smallthings.email.compat.feature.account.setup.featureAccountSetupModule
import app.smallthings.email.compat.feature.onboarding.permissions.featureOnboardingPermissionsModule
import app.smallthings.email.compat.feature.settings.import.featureSettingsImportModule
import app.smallthings.email.feature.debug.settings.inject.featureDebugSettingsModule
import org.koin.dsl.module

val featureLauncherModule = module {
    includes(
        featureOnboardingPermissionsModule,
        featureSettingsImportModule,
        featureAccountSetupModule,
        featureAccountEditModule,
        featureDebugSettingsModule,
    )
}
