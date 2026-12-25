package app.smallthings.email.app.common.account

import android.graphics.drawable.Drawable
import app.smallthings.email.android.R as ThemeCommonR
import app.smallthings.email.app.common.account.data.AccountDisplayOrderManager
import app.smallthings.email.app.common.account.data.AccountLocalDataSource
import app.smallthings.email.app.common.account.data.DefaultAccountDisplayOrderManager
import app.smallthings.email.app.common.account.data.DefaultAccountProfileLocalDataSource
import app.smallthings.email.app.common.account.data.DefaultLegacyAccountManager
import app.smallthings.email.app.common.account.data.DefaultLegacyAccountRepository
import app.smallthings.email.app.common.account.data.LegacyAccountCache
import app.smallthings.email.app.common.account.data.LegacyAccountLocalDataSource
import app.smallthings.email.app.common.account.data.LegacyInMemoryAccountCache
import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract
import app.smallthings.email.core.android.account.AccountDefaultsProvider
import app.smallthings.email.core.android.account.AccountPreferences as Defaults
import app.smallthings.email.core.android.account.FixedAccountSettings
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.LegacyAccountRepository
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.keys.GeneratedFeatureFlagKey
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.feature.account.avatar.AvatarIcon
import app.smallthings.email.feature.account.avatar.AvatarIconCatalog
import app.smallthings.email.feature.account.avatar.AvatarMonogramCreator
import app.smallthings.email.feature.account.avatar.DefaultAvatarIconCatalog
import app.smallthings.email.feature.account.avatar.DefaultAvatarMonogramCreator
import app.smallthings.email.feature.account.core.AccountCoreExternalContract.AccountProfileLocalDataSource
import app.smallthings.email.feature.account.profile.AccountProfileRepository
import app.smallthings.email.feature.account.storage.featureAccountStorageLegacyModule
import app.smallthings.email.feature.notification.NotificationSettings
import app.smallthings.email.feature.notification.NotificationVibration
import app.smallthings.email.legacy.CoreResourceProvider
import app.smallthings.email.legacy.preferences.ImportedAccountPublisher
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.first
import org.koin.android.ext.koin.androidApplication
import org.koin.android.ext.koin.androidContext
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.module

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

    single {
        DefaultLegacyAccountManager(
            accountStorage = get(),
            accountCache = get(),
            accountDisplayOrderManager = get(),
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
            avatarMonogramCreator = get(),
            accountDefaultsProvider = get(),
            featureFlagProvider = get(),
            messageStoreManager = get(),
        )
    }
}

internal class AccountColorPicker(
    private val repository: AccountProfileRepository,
    private val accountColors: ImmutableList<Int>,
) {
    suspend fun pickColor(): Int {
        val profiles = repository.getAll().first()
        val usedCounts = profiles.groupingBy { it.color }.eachCount()

        val minCount = accountColors.minOf { usedCounts[it] ?: 0 }
        val candidates = accountColors.filter {
            (usedCounts[it] ?: 0) == minCount
        }

        return if (candidates.isNotEmpty()) {
            candidates.shuffled().first()
        } else {
            accountColors.shuffled().first()
        }
    }
}

@Suppress("MagicNumber")
internal class DefaultAccountDefaultsProvider(
    private val resourceProvider: CoreResourceProvider,
    private val featureFlagProvider: FeatureFlagProvider,
) : AccountDefaultsProvider {

    @Suppress("LongMethod")
    override fun applyDefaults(account: LegacyAccount): LegacyAccount {
        val identity = Identity(
            signatureUse = Defaults.flag("signatureUse"),
            signature = null,
            description = resourceProvider.defaultIdentityDescription(),
        )

        val defaults = account.copy(
            automaticCheckIntervalMinutes = Defaults.number("automaticCheckIntervalMinutes"),
            accountNumber = Defaults.number("accountNumber"),
            isNotifyNewMail = Defaults.flag("notifyOnCreation"),
            folderNotifyNewMailMode = Defaults.mode("folderNotifyNewMailMode"),
            isNotifySelfNewMail = Defaults.flag("notifySelfNewMail"),
            messagesNotificationChannelVersion = Defaults.number("messagesNotificationChannelVersion"),
            folderDisplayMode = Defaults.mode("folderDisplayMode"),
            folderSyncMode = Defaults.mode("folderSyncMode"),
            folderPushMode = Defaults.mode("folderPushMode"),
            sortType = Defaults.sort,
            sortAscending = mapOf(Defaults.sort to Defaults.flag("sortAscending")),
            showPictures = Defaults.pictures,
            isSignatureBeforeQuotedText = Defaults.flag("signatureBeforeQuotedText"),
            expungePolicy = Defaults.expunge,
            importedAutoExpandFolder = null,
            legacyInboxFolder = null,
            maxPushFolders = Defaults.number("maxPushFolders"),
            isSubscribedFoldersOnly = Defaults.flag("subscribedFoldersOnly"),
            quoteStyle = Defaults.quote,
            isSyncRemoteDeletions = Defaults.flag("syncRemoteDeletions"),
            openPgpKey = Defaults.long("cryptoKey"),
            isRemoteSearchFullText = Defaults.flag("remoteSearchFullText"),
            remoteSearchNumResults = Defaults.number("remoteSearchNumResults"),
            isUploadSentMessages = Defaults.flag("uploadSentMessages"),
            lastSyncTime = Defaults.long("lastSyncTime"),
            lastFolderListRefreshTime = Defaults.long("lastFolderListRefreshTime"),
            archiveFolderSelection = Defaults.selection,
            draftsFolderSelection = Defaults.selection,
            sentFolderSelection = Defaults.selection,
            spamFolderSelection = Defaults.selection,
            trashFolderSelection = Defaults.selection,
            identities = listOf(identity),
            notificationSettings = NotificationSettings(
                isRingEnabled = Defaults.flag("ring"),
                ringtone = Defaults.ringtone,
                light = Defaults.light,
                vibration = NotificationVibration.DEFAULT,
            ),
        )
        return FixedAccountSettings.applyTo(defaults)
    }

    override fun applyOverwrites(account: LegacyAccount, storage: Storage): LegacyAccount {
        val stored = storage.contains("${account.id}.notifyNewMail")
        // A missing primary key ignores the self-only entry. Read the flag
        // independently for each field, as the provider may change.
        fun notification(name: String) = if (stored) {
            storage.getBoolean("${account.id}.$name", Defaults.flag(name))
        } else {
            featureFlagProvider.provide(GeneratedFeatureFlagKey.EMAIL_NOTIFICATION_DEFAULT)
                .whenEnabledOrNot(onEnabled = { true }, onDisabledOrUnavailable = { false })
        }
        return account.copy(
            isNotifyNewMail = notification("notifyNewMail"),
            isNotifySelfNewMail = notification("notifySelfNewMail"),
        )
    }
}
