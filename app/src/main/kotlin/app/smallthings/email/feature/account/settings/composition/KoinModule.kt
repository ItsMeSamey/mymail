package app.smallthings.email.legacy.activity.setup

import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract.AccountSetupCompositionLauncher
import app.smallthings.email.legacy.activity.account.identity.LegacyIdentitySignatureWebViewConfigurator
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val setUpModule = module {
    factory {
        LegacyIdentitySignatureWebViewConfigurator(
            webViewConfigProvider = get(),
            displayHtmlUiFactory = get(),
            htmlSignatureSanitizer = get(),
        )
    }
    viewModel { (accountId: String) ->
        AccountSetupCompositionViewModel(
            legacyAccountManager = get(),
            accountUuid = accountId,
            resources = get(),
            emailAddressValidator = get(),
            legacyIdentitySignatureWebViewConfigurator = get(),
        )
    }

    single {
        AccountSetupCompositionLauncher(AccountSetupComposition.Companion::actionEditCompositionSettings)
    }
}
