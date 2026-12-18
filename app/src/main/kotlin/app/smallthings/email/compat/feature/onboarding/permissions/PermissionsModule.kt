package app.smallthings.email.compat.feature.onboarding.permissions

import app.smallthings.email.compat.core.android.permissions.corePermissionsAndroidModule
import app.smallthings.email.compat.feature.onboarding.permissions.ui.PermissionsViewModel
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val featureOnboardingPermissionsModule: Module = module {
    includes(corePermissionsAndroidModule)

    viewModel {
        PermissionsViewModel(
            permissionChecker = get(),
        )
    }
}
