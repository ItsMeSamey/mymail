package app.smallthings.email.app.common.account

import android.graphics.drawable.Drawable
import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import app.smallthings.email.app.common.account.data.AccountDisplayOrderManager
import app.smallthings.email.app.common.account.data.AccountFolderUpdater
import app.smallthings.email.app.common.account.data.AccountLocalDataSource
import app.smallthings.email.app.common.account.data.DefaultAccountDisplayOrderManager
import app.smallthings.email.app.common.account.data.DefaultAccountProfileLocalDataSource
import app.smallthings.email.app.common.account.data.DefaultLegacyAccountManager
import app.smallthings.email.app.common.account.data.DefaultLegacyAccountRepository
import app.smallthings.email.app.common.account.data.LegacyAccountCache
import app.smallthings.email.app.common.account.data.LegacyAccountFolderUpdater
import app.smallthings.email.app.common.account.data.LegacyAccountLocalDataSource
import app.smallthings.email.app.common.account.data.LegacyInMemoryAccountCache
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.LegacyAccountRepository
import app.smallthings.email.feature.account.avatar.AvatarIcon
import app.smallthings.email.feature.account.avatar.AvatarIconCatalog
import app.smallthings.email.feature.account.avatar.AvatarMonogramCreator
import app.smallthings.email.feature.account.avatar.DefaultAvatarIconCatalog
import app.smallthings.email.feature.account.avatar.DefaultAvatarMonogramCreator
import app.smallthings.email.feature.account.core.AccountCoreExternalContract.AccountProfileLocalDataSource
import app.smallthings.email.feature.account.storage.legacy.featureAccountStorageLegacyModule
import app.smallthings.email.legacy.preferences.ImportedAccountPublisher
import org.koin.android.ext.koin.androidApplication
import org.koin.android.ext.koin.androidContext
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.module
import app.smallthings.email.compat.core.ui.legacy.theme2.common.R as ThemeCommonR

internal val appCommonAccountModule = module {
    includes(featureAccountStorageLegacyModule)

    single<AccountLocalDataSource> {
        LegacyAccountLocalDataSource(
            storageProvider = get(),
            accountStorageHandler = get(),
            accountDefaultsProvider = get(),
        )
    }

    single<LegacyAccountCache> {
        LegacyInMemoryAccountCache()
    }

    single<AccountDisplayOrderManager> {
        DefaultAccountDisplayOrderManager(
            storageProvider = get(),
        )
    }

    single<AccountFolderUpdater> {
        LegacyAccountFolderUpdater(
            localStoreProvider = get(),
            logger = get(),
        )
    }

    single {
        DefaultLegacyAccountManager(
            accountStorage = get(),
            accountCache = get(),
            accountDisplayOrderManager = get(),
            accountFolderUpdater = get(),
        )
    } bind LegacyAccountManager::class

    single<ImportedAccountPublisher> { get<DefaultLegacyAccountManager>() }

    single<AccountProfileLocalDataSource> {
        DefaultAccountProfileLocalDataSource(
            accountManager = get(),
            dataMapper = get(),
        )
    }

    single<AccountDefaultsProvider> {
        DefaultAccountDefaultsProvider(
            resourceProvider = get(),
            featureFlagProvider = get(),
        )
    }

    factory<ImmutableList<Int>>(named("AccountColors")) {
        androidContext().resources.getIntArray(
            ThemeCommonR.array.account_colors,
        ).toList().toImmutableList()
    }

    factory {
        AccountColorPicker(
            repository = get(),
            accountColors = get(named("AccountColors")),
        )
    }

    single<AvatarIconCatalog<AvatarIcon<Drawable>>> {
        DefaultAvatarIconCatalog()
    }

    factory<AvatarMonogramCreator> {
        DefaultAvatarMonogramCreator()
    }

    factory<LegacyAccountRepository> {
        DefaultLegacyAccountRepository(
            accountManager = get(),
        )
    }

    factory<AccountSetupExternalContract.AccountCreator> {
        AccountCreator(
            accountColorPicker = get(),
            localFoldersCreator = get(),
            accountManager = get(),
            context = androidApplication(),
            messagingController = get(),
            backendManager = get(),
            deletePolicyProvider = get(),
            avatarMonogramCreator = get(),
            unifiedInboxConfigurator = get(),
            accountDefaultsProvider = get(),
            featureFlagProvider = get(),
            getFolderIdsForTypeUseCase = get(),
            setPushForFolderUseCase = get(),
        )
    }
}
