package app.smallthings.email.compat.feature.settings.import

import app.smallthings.email.compat.feature.settings.import.ui.AuthViewModel
import app.smallthings.email.compat.feature.settings.import.ui.SettingsImportViewModel
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.named
import org.koin.dsl.module

val featureSettingsImportModule = module {
    viewModel {
        SettingsImportViewModel(
            contentResolver = get(),
            settingsImporter = get(),
            accountActivator = get(),
            logger = get(),
            qrCodeSettingsReleaser = getOrNull(),
            qrHandoffCleanupScope = get(named("AppCoroutineScope")),
        )
    }

    viewModel {
        AuthViewModel(
            application = get(),
            accountManager = get(),
            getOAuthRequestIntent = get(),
            logger = get(),
        )
    }

}
