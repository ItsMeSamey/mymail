package app.smallthings.email.compat.feature.account.setup

import android.content.Context
import app.smallthings.email.android.R
import app.smallthings.email.compat.autodiscovery.api.AutoDiscovery
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryRegistry
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryService
import app.smallthings.email.compat.autodiscovery.service.RealAutoDiscoveryRegistry
import app.smallthings.email.compat.autodiscovery.service.RealAutoDiscoveryService
import app.smallthings.email.compat.feature.account.common.domain.entity.Account
import app.smallthings.email.compat.feature.account.common.featureAccountCommonModule
import app.smallthings.email.compat.feature.account.oauth.featureAccountOAuthModule
import app.smallthings.email.compat.feature.account.server.settings.featureAccountServerSettingsModule
import app.smallthings.email.compat.feature.account.server.validation.featureAccountServerValidationModule
import app.smallthings.email.compat.feature.account.setup.domain.DomainContract
import app.smallthings.email.compat.feature.account.setup.domain.usecase.CreateAccount
import app.smallthings.email.compat.feature.account.setup.domain.usecase.GetAutoDiscovery
import app.smallthings.email.compat.feature.account.setup.domain.usecase.GetSpecialFolderOptions
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryViewModel
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountViewModel
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsContract
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsValidator
import app.smallthings.email.compat.feature.account.setup.ui.options.display.DisplayOptionsViewModel
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsViewModel
import app.smallthings.email.compat.feature.account.setup.ui.specialfolders.SpecialFoldersViewModel
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.mail.folders.FolderFetcher
import app.smallthings.email.legacy.mail.store.imap.ImapFolderFetcher
import okhttp3.OkHttpClient
import org.koin.core.module.Module
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.named
import org.koin.dsl.module

val featureAccountSetupModule: Module = module {
    includes(
        featureAccountCommonModule,
        featureAccountOAuthModule,
        featureAccountServerValidationModule,
        featureAccountServerSettingsModule,
    )

    single<OkHttpClient> {
        OkHttpClient()
    }

    single<AutoDiscoveryRegistry> {
        val extraAutoDiscoveries = get<List<AutoDiscovery>>(named("extraAutoDiscoveries"))
        RealAutoDiscoveryRegistry(
            autoDiscoveries = RealAutoDiscoveryRegistry.createDefaultAutoDiscoveries(
                okHttpClient = get(),
            ) + extraAutoDiscoveries,
        )
    }

    single<AutoDiscoveryService> {
        RealAutoDiscoveryService(
            autoDiscoveryRegistry = get(),
        )
    }

    single<DomainContract.UseCase.GetAutoDiscovery> {
        GetAutoDiscovery(
            service = get(),
            oauthProvider = get(),
        )
    }

    factory<DomainContract.UseCase.CreateAccount> {
        CreateAccount(
            accountCreator = get(),
        )
    }

    factory<DisplayOptionsContract.Validator> { DisplayOptionsValidator() }

    viewModel {
        AccountAutoDiscoveryViewModel(
            getAutoDiscovery = get(),
            accountStateRepository = get(),
            oAuthViewModel = get(),
        )
    }

    factory<FolderFetcher> {
        ImapFolderFetcher(
            trustedSocketFactory = get(),
            oAuth2TokenProviderFactory = get(),
            clientInfoAppName = get(named("ClientInfoAppName")),
            clientInfoAppVersion = get(named("ClientInfoAppVersion")),
        )
    }

    factory<DomainContract.UseCase.GetSpecialFolderOptions> {
        GetSpecialFolderOptions(folderFetcher = get())
    }

    viewModel {
        SpecialFoldersViewModel(
            getSpecialFolderOptions = get(),
            accountStateRepository = get(),
        )
    }

    viewModel {
        DisplayOptionsViewModel(
            validator = get(),
            accountStateRepository = get(),
            accountOwnerNameProvider = get(),
        )
    }

    viewModel {
        SyncOptionsViewModel(
            accountStateRepository = get(),
            intervals = get<Context>().resources.getStringArray(R.array.check_frequency_values).map(String::toInt),
        )
    }

    viewModel {
        CreateAccountViewModel(
            createAccount = get(),
            accountStateRepository = get(),
        )
    }
}

interface AccountSetupExternalContract {

    fun interface AccountCreator {
        suspend fun createAccount(account: Account): AccountCreatorResult

        sealed interface AccountCreatorResult {
            data class Success(val accountId: AccountId) : AccountCreatorResult
            data class Error(val message: String) : AccountCreatorResult
        }
    }

    fun interface AccountOwnerNameProvider {
        suspend fun getOwnerName(): String?
    }
}
