package app.smallthings.email.legacy.account

import app.smallthings.email.compat.feature.account.common.AccountCommonExternalContract
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract
import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract
import app.smallthings.email.compat.feature.settings.import.SettingsImportExternalContract
import app.smallthings.email.feature.account.usecase.GetDefaultAccountId
import org.koin.dsl.module

val newAccountModule = module {
    factory<AccountSetupExternalContract.AccountOwnerNameProvider> {
        AccountOwnerNameProvider(
            accountManager = get(),
            getDefaultAccountId = get(),
        )
    }

    factory<AccountCommonExternalContract.AccountStateLoader> {
        AccountStateLoader(
            accountManager = get(),
        )
    }

    factory<AccountEditExternalContract.AccountServerSettingsUpdater> {
        AccountServerSettingsUpdater(
            accountManager = get(),
        )
    }

    factory<SettingsImportExternalContract.AccountActivator> {
        AccountActivator(
            context = get(),
            accountManager = get(),
            messagingController = get(),
        )
    }

    factory<DeletePolicyProvider> { DefaultDeletePolicyProvider() }
}
