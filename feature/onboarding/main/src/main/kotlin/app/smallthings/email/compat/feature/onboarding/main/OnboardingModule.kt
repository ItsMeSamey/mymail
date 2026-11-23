package app.smallthings.email.compat.feature.onboarding.main

import app.smallthings.email.compat.feature.onboarding.main.navigation.DefaultOnboardingNavigation
import app.smallthings.email.compat.feature.onboarding.main.navigation.OnboardingNavigation
import app.smallthings.email.compat.feature.onboarding.permissions.featureOnboardingPermissionsModule
import org.koin.core.module.Module
import org.koin.dsl.module

val featureOnboardingModule: Module = module {
    single<OnboardingNavigation> { DefaultOnboardingNavigation() }

    includes(
        featureOnboardingPermissionsModule,
    )
}
