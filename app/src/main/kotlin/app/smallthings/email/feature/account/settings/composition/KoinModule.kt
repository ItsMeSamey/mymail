package app.smallthings.email.legacy.activity.setup

import app.smallthings.email.compat.feature.launcher.FeatureLauncherExternalContract.AccountSetupCompositionLauncher
import app.smallthings.email.legacy.activity.account.identity.LegacyIdentitySignatureWebViewConfigurator
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val setUpModule = module {
    factory {
        LegacyIdentitySignatureWebViewConfigurator(
            webViewConfigProvider = get(),
            displayHtmlFactory = get(),
            htmlSettingsProvider = get(),
            htmlSignatureSanitizer = get(),
        )
    }
    viewModel { (accountId: String) ->
        AccountSetupCompositionViewModel(
            legacyAccountManager = get(),
            accountUuid = accountId,
            resources = get(),
            legacyIdentitySignatureWebViewConfigurator = get(),
        )
    }

    single {
        AccountSetupCompositionLauncher(AccountSetupComposition.Companion::actionEditCompositionSettings)
    }
}
