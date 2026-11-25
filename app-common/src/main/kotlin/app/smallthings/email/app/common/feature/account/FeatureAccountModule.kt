package app.smallthings.email.app.common.feature.account

import androidx.work.WorkerParameters
import app.smallthings.email.app.common.account.data.DefaultLegacyAccountManager
import app.smallthings.email.app.common.feature.account.usecase.DefaultDeleteAccount
import app.smallthings.email.app.common.feature.account.usecase.DefaultGetDefaultAccountId
import app.smallthings.email.feature.account.AccountRepository
import app.smallthings.email.feature.account.settings.api.BackgroundAccountRemover
import app.smallthings.email.feature.account.usecase.DeleteAccount
import app.smallthings.email.feature.account.usecase.GetDefaultAccountId
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

internal val appCommonFeatureAccountModule = module {
    factory<GetDefaultAccountId> {
        DefaultGetDefaultAccountId(
            accountManager = get(),
        )
    }

    factory<DeleteAccount> {
        DefaultDeleteAccount(
            accountRepository = get(),
        )
    }

    single<AccountRepository> {
        DefaultAccountRepository(
            accountManager = get<DefaultLegacyAccountManager>(),
        )
    }

    factory {
        AccountRemover(
            localStoreProvider = get(),
            messagingController = get(),
            backendManager = get(),
            localKeyStoreManager = get(),
            accountManager = get(),
            accountRepository = get(),
            unifiedInboxConfigurator = get(),
            avatarImageRepository = get(),
            messageStoreManager = get(),
            mailSyncWorkerManager = get(),
            backgroundAccountRemover = get(),
            logger = get(),
            removalGate = getOrNull(),
        )
    }
    factory { (parameters: WorkerParameters) ->
        AccountRemoverWorker(
            accountRemover = get(),
            notificationController = get(),
            context = androidContext(),
            workerParams = parameters,
        )
    }
    factory<BackgroundAccountRemover> {
        DefaultBackgroundAccountRemover(
            context = androidContext(),
            accountManager = get(),
        )
    }
}
