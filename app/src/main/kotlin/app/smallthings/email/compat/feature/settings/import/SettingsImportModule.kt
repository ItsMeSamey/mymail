package app.smallthings.email.compat.feature.settings.import

import app.smallthings.email.compat.feature.settings.import.ui.AuthViewModel
import app.smallthings.email.compat.feature.settings.import.ui.SettingsImportViewModel
import app.smallthings.email.feature.account.AccountId
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val featureSettingsImportModule = module {
    viewModel {
        SettingsImportViewModel(
            contentResolver = get(),
            settingsImporter = get(),
            accountActivator = get(),
            logger = get(),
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

interface SettingsImportExternalContract {
    /**
     * Activate account after server password(s) have been provided on settings import.
     */
    interface AccountActivator {
        fun saveAccountPasswords(accountId: AccountId, incomingServerPassword: String?, outgoingServerPassword: String?)

        fun enableAccount(accountId: AccountId)
    }
}
