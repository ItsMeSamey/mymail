package app.smallthings.email.legacy.preferences

import kotlin.time.ExperimentalTime
import app.smallthings.email.core.preference.DefaultPreferenceChangeBroker
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.PendingPreferenceWrites
import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangePublisher
import app.smallthings.email.core.preference.clientid.ClientIdPreferenceManager
import app.smallthings.email.core.preference.clientid.DefaultClientIdPreferenceManager
import app.smallthings.email.core.preference.debugging.DebuggingSettingsPreferenceManager
import app.smallthings.email.core.preference.debugging.DefaultDebuggingSettingsPreferenceManager
import app.smallthings.email.core.preference.display.DefaultDisplaySettingsPreferenceManager
import app.smallthings.email.core.preference.display.DisplaySettingsPreferenceManager
import app.smallthings.email.core.preference.display.coreSettings.DefaultDisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.preference.display.inboxSettings.DefaultDisplayInboxSettingsPreferenceManager
import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettingsPreferenceManager
import app.smallthings.email.core.preference.display.miscSettings.DefaultDisplayMiscSettingsPreferenceManager
import app.smallthings.email.core.preference.display.miscSettings.DisplayMiscSettingsPreferenceManager
import app.smallthings.email.core.preference.display.visualSettings.DefaultDisplayVisualSettingsPreferenceManager
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettingsPreferenceManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.DefaultMessageListPreferencesManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.core.preference.interaction.DefaultInteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.network.DefaultNetworkSettingsPreferenceManager
import app.smallthings.email.core.preference.network.NetworkSettingsPreferenceManager
import app.smallthings.email.core.preference.notification.DefaultNotificationPreferenceManager
import app.smallthings.email.core.preference.notification.NotificationPreferenceManager
import app.smallthings.email.core.preference.privacy.DefaultPrivacySettingsPreferenceManager
import app.smallthings.email.core.preference.privacy.PrivacySettingsPreferenceManager
import org.koin.core.qualifier.named
import org.koin.dsl.bind
import org.koin.dsl.binds
import org.koin.dsl.module

val preferencesModule = module {
    factory {
        SettingsExporter(
            contentResolver = get(),
            accountManager = get(),
            storageProvider = get(),
            folderSettingsProvider = get(),
            folderQueryRepository = get(),
            notificationSettingsUpdater = get(),
            filePrefixProvider = get(),
            isDebugBuild = get<app.smallthings.email.core.common.appConfig.PlatformConfigProvider>().isDebug,
        )
    }
    factory { FolderSettingsProvider(remoteFolderDetailsRepository = get()) }
    single { PendingPreferenceWrites(storageProvider = get(), logger = get()) }
    single<PrivacySettingsPreferenceManager> {
        DefaultPrivacySettingsPreferenceManager(
            logger = get(),
            storageProvider = get(),
            preferenceChangeBroker = get(),
            writes = get(),
        )
    }
    single<NotificationPreferenceManager> {
        DefaultNotificationPreferenceManager(
            logger = get(),
            storageProvider = get(),
            preferenceChangeBroker = get(),
            writes = get(),
        )
    }
    single<DisplayCoreSettingsPreferenceManager> {
        DefaultDisplayCoreSettingsPreferenceManager(
            logger = get(),
            storageProvider = get(),
            preferenceChangeBroker = get(),
        )
    }
    single<DisplayInboxSettingsPreferenceManager> {
        DefaultDisplayInboxSettingsPreferenceManager(
            logger = get(),
            storageProvider = get(),
            preferenceChangeBroker = get(),
            writes = get(),
        )
    }
    single<DisplayVisualSettingsPreferenceManager> {
        DefaultDisplayVisualSettingsPreferenceManager(
            logger = get(),
            storageProvider = get(),
            messageListPreferences = get(),
            preferenceChangeBroker = get(),
            writes = get(),
        )
    }
    single<DisplayMiscSettingsPreferenceManager> {
        DefaultDisplayMiscSettingsPreferenceManager(
            logger = get(),
            storageProvider = get(),
            preferenceChangeBroker = get(),
            writes = get(),
        )
    }
    single<InteractionSettingsPreferenceManager> {
        DefaultInteractionSettingsPreferenceManager(
            logger = get(),
            storageProvider = get(),
            preferenceChangeBroker = get(),
            writes = get(),
        )
    }
    single<DisplaySettingsPreferenceManager> {
        DefaultDisplaySettingsPreferenceManager(
            logger = get(),
            coreSettingsPreferenceManager = get(),
            inboxSettingsPreferenceManager = get(),
            visualSettingsPreferenceManager = get(),
            miscSettingsPreferenceManager = get(),
        )
    }
    single<MessageListPreferencesManager> {
        DefaultMessageListPreferencesManager(
            logger = get(),
            storageProvider = get(),
            preferenceChangeBroker = get(),
            writes = get(),
        )
    }
    single<NetworkSettingsPreferenceManager> {
        DefaultNetworkSettingsPreferenceManager(
            logger = get(),
            storageProvider = get(),
            preferenceChangeBroker = get(),
            writes = get(),
        )
    }
    single<ClientIdPreferenceManager> {
        DefaultClientIdPreferenceManager(
            storageProvider = get(),
            preferenceChangeBroker = get(),
        )
    }
    single<DebuggingSettingsPreferenceManager> {
        DefaultDebuggingSettingsPreferenceManager(
            logger = get(),
            storageProvider = get(),
            loggingControl = get(),
            debugLogConfigurator = get(),
            platformConfigProvider = get(),
            preferenceChangeBroker = get(),
            writes = get(),
        )
    }
    single {
        DefaultGeneralSettingsManager(
            storageProvider = get(),
            coroutineScope = get(named("AppCoroutineScope")),
            privacySettingsPreferenceManager = get(),
            notificationPreferenceManager = get(),
            displaySettingsSettingsPreferenceManager = get(),
            displayCoreSettingsPreferenceManager = get(),
            displayInboxSettingsPreferenceManager = get(),
            displayVisualSettingsPreferenceManager = get(),
            messageListPreferencesManager = get(),
            displayMiscSettingsPreferenceManager = get(),
            networkSettingsPreferenceManager = get(),
            debuggingSettingsPreferenceManager = get(),
            interactionSettingsPreferenceManager = get(),
            platformConfigProvider = get(),
            logger = get(),
            pendingWrites = get(),
        )
    } bind GeneralSettingsManager::class
    single {
        DefaultDrawerConfigManager(
            displayInboxSettingsPreferenceManager = get(),
            displayVisualSettingsPreferenceManager = get(),
        )
    } bind DrawerConfigManager::class

    factory { SettingsFileParser() }

    factory { GeneralSettingsValidator() }
    factory { GeneralSettingsUpgrader() }
    factory {
        GeneralSettingsWriter(
            storageProvider = get(),
            generalSettingsManager = get(),
            changePublisher = get(),
            pendingWrites = get(),
        )
    }

    factory { AccountSettingsValidator() }

    factory { IdentitySettingsUpgrader(generalSettingsManager = get()) }
    factory { FolderSettingsUpgrader(generalSettingsManager = get()) }
    factory { ServerSettingsUpgrader(generalSettingsManager = get()) }

    factory {
        AccountSettingsUpgrader(
            identitySettingsUpgrader = get(),
            folderSettingsUpgrader = get(),
            serverSettingsUpgrader = get(),
            generalSettingsManager = get(),
        )
    }

    factory {
        @OptIn(ExperimentalTime::class)
        AccountSettingsWriter(
            accountManager = get(),
            importedAccountPublisher = get(),
            localFoldersCreator = get(),
            clock = get(),
            serverSettingsDtoSerializer = get(),
            context = get(),
            generalSettingsManager = get(),
            avatarImageRepository = get()
        )
    }

    factory { UnifiedInboxConfigurator(accountManager = get(), generalSettingsManager = get()) }

    factory {
        SettingsImporter(
            settingsFileParser = get(),
            generalSettingsValidator = get(),
            accountSettingsValidator = get(),
            generalSettingsUpgrader = get(),
            accountSettingsUpgrader = get(),
            generalSettingsWriter = get(),
            accountSettingsWriter = get(),
            unifiedInboxConfigurator = get(),
        )
    }

    single { DefaultPreferenceChangeBroker() }
        .binds(
            arrayOf(
                PreferenceChangePublisher::class,
                PreferenceChangeBroker::class,
            ),
        )
}
