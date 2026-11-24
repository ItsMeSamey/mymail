package app.smallthings.email.legacy.preferences

import app.smallthings.email.legacy.LegacyMail
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.PreferenceChangePublisher
import app.smallthings.email.core.preference.debugging.DebuggingSettingsPreferenceManager
import app.smallthings.email.core.preference.display.DisplaySettingsPreferenceManager
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingKey
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettingsPreferenceManager
import app.smallthings.email.core.preference.display.miscSettings.DisplayMiscSettingsPreferenceManager
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettingsPreferenceManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.network.NetworkSettingsPreferenceManager
import app.smallthings.email.core.preference.notification.NotificationPreferenceManager
import app.smallthings.email.core.preference.privacy.PrivacySettingsPreferenceManager
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageProvider

private const val TAG = "DefaultGeneralSettingsManager"

/**
 * Retrieve and modify general settings.
 *
 * Currently general settings are split between [LegacyMail] and [GeneralSettings]. The goal is to move everything over to
 * [GeneralSettings] and get rid of [LegacyMail].
 *
 * The [GeneralSettings] instance managed by this class is updated with state from [LegacyMail] when [LegacyMail.saveSettingsAsync] is
 * called.
 */
@Suppress("LongParameterList")
internal class DefaultGeneralSettingsManager(
    private val storageProvider: StorageProvider,
    private val coroutineScope: CoroutineScope,
    private val changePublisher: PreferenceChangePublisher,
    private val privacySettingsPreferenceManager: PrivacySettingsPreferenceManager,
    private val notificationPreferenceManager: NotificationPreferenceManager,
    private val displaySettingsSettingsPreferenceManager: DisplaySettingsPreferenceManager,
    private val displayCoreSettingsPreferenceManager: DisplayCoreSettingsPreferenceManager,
    private val displayInboxSettingsPreferenceManager: DisplayInboxSettingsPreferenceManager,
    private val displayVisualSettingsPreferenceManager: DisplayVisualSettingsPreferenceManager,
    private val messageListPreferencesManager: MessageListPreferencesManager,
    private val displayMiscSettingsPreferenceManager: DisplayMiscSettingsPreferenceManager,
    private val networkSettingsPreferenceManager: NetworkSettingsPreferenceManager,
    private val debuggingSettingsPreferenceManager: DebuggingSettingsPreferenceManager,
    private val interactionSettingsPreferenceManager: InteractionSettingsPreferenceManager,
    private val backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val platformConfigProvider: PlatformConfigProvider,
    private val logger: Logger,
) : GeneralSettingsManager {
    val mutex = Mutex()
    private val generalSettings = privacySettingsPreferenceManager.getConfigFlow()
        .map { privacy ->
            GeneralSettings(privacy = privacy, platformConfigProvider = platformConfigProvider)
        }
        .combine(notificationPreferenceManager.getConfigFlow()) { generalSettings, notificationSettings ->
            generalSettings.copy(
                notification = notificationSettings,
            )
        }
        .combine(displaySettingsSettingsPreferenceManager.getConfigFlow()) { generalSettings, displaySettings ->
            generalSettings.copy(
                display = displaySettings,
            )
        }
        .combine(messageListPreferencesManager.getConfigFlow()) { generalSettings, messageListSettings ->
            logger.debug(TAG) { "messageListSettings: $messageListSettings" }
            generalSettings.copy(
                display = generalSettings.display.copy(
                    visualSettings = generalSettings.display.visualSettings.copy(
                        messageListSettings = messageListSettings,
                    ),
                ),
            )
        }
        .combine(networkSettingsPreferenceManager.getConfigFlow()) { generalSettings, networkSettings ->
            generalSettings.copy(
                network = networkSettings,
            )
        }
        .combine(debuggingSettingsPreferenceManager.getConfigFlow()) { generalSettings, debuggingSettings ->
            generalSettings.copy(
                debugging = debuggingSettings,
            )
        }
        .combine(interactionSettingsPreferenceManager.getConfigFlow()) { generalSettings, interactionSettings ->
            generalSettings.copy(interaction = interactionSettings)
        }
        .stateIn(
            scope = coroutineScope,
            // Synchronous readers need the latest preferences even when no UI is collecting.
            started = SharingStarted.Eagerly,
            initialValue = GeneralSettings(platformConfigProvider = platformConfigProvider),
        )

    @Deprecated("This only exists for collaboration with the K9 class")
    val storage: Storage
        get() = storageProvider.storage

    @Deprecated(
        message = "Use PreferenceManager<GeneralSettings>.getConfig() instead",
        replaceWith = ReplaceWith(expression = "getConfig()"),
    )
    @Synchronized
    override fun getSettings(): GeneralSettings = getConfig()

    @Deprecated(
        message = "Use PreferenceManager<GeneralSettings>.getConfigFlow() instead",
        replaceWith = ReplaceWith(expression = "getConfigFlow()"),
    )
    override fun getSettingsFlow(): Flow<GeneralSettings> = generalSettings

    override fun getConfig(): GeneralSettings {
        val snapshot = generalSettings.value
        val core = displayCoreSettingsPreferenceManager.getConfig()
        return if (snapshot.display.coreSettings == core) snapshot
        else snapshot.copy(display = snapshot.display.copy(coreSettings = core))
    }

    override fun getConfigFlow(): Flow<GeneralSettings> = generalSettings

    fun reloadImportedDisplay(keys: Set<DisplayCoreSettingKey>) = displayCoreSettingsPreferenceManager.reloadImported(keys)

    @Synchronized
    fun loadSettings() {
        LegacyMail.loadPrefs(storageProvider.storage)
    }

    @Deprecated(message = "This only exists for collaboration with the K9 class")
    fun saveSettingsAsync() {
        enqueueRemainingSettings(getConfig())
    }

    override fun save(config: GeneralSettings) {
        // Admit the caller's explicit display change before dispatch. A later picker choice
        // supersedes this revision even when the remaining storage work is still queued.
        val core = config.display.coreSettings
        if (core != displayCoreSettingsPreferenceManager.getConfig()) displayCoreSettingsPreferenceManager.save(core)
        enqueueRemainingSettings(config)
    }

    private fun enqueueRemainingSettings(config: GeneralSettings) {
        coroutineScope.launch(backgroundDispatcher) {
            mutex.withLock {
                saveSettings()
                privacySettingsPreferenceManager.save(config.privacy)
                notificationPreferenceManager.save(config.notification)
                displayInboxSettingsPreferenceManager.save(config.display.inboxSettings)
                displayVisualSettingsPreferenceManager.save(config.display.visualSettings)
                messageListPreferencesManager.save(config.display.visualSettings.messageListSettings)
                displayMiscSettingsPreferenceManager.save(config.display.miscSettings)
                networkSettingsPreferenceManager.save(config.network)
                debuggingSettingsPreferenceManager.save(config.debugging)
                interactionSettingsPreferenceManager.save(config.interaction)
            }
        }
    }

    @Synchronized
    private fun saveSettings() {
        val editor = storageProvider.createStorageEditor()
        LegacyMail.save(editor)
        editor.commit()
        changePublisher.publish()
    }
}
