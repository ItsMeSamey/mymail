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
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.PendingPreferenceWrites
import app.smallthings.email.core.preference.PreferenceManager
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
 * Typed updates are admitted against the subgroup snapshots. Legacy-only values are persisted separately.
 */
@Suppress("LongParameterList")
internal class DefaultGeneralSettingsManager(
    private val storageProvider: StorageProvider,
    private val coroutineScope: CoroutineScope,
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
    private val pendingWrites: PendingPreferenceWrites,
) : GeneralSettingsManager {
    private val admissionLock = Any()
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
            // Keep a current aggregate for consumers that start collecting later.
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

    override fun getConfig(): GeneralSettings = readConfig()

    private fun readConfig(): GeneralSettings {
        val display = displaySettingsSettingsPreferenceManager.getConfig()
        return GeneralSettings(
            platformConfigProvider = platformConfigProvider,
            privacy = privacySettingsPreferenceManager.getConfig(),
            notification = notificationPreferenceManager.getConfig(),
            display = display.copy(
                visualSettings = display.visualSettings.copy(
                    messageListSettings = messageListPreferencesManager.getConfig(),
                ),
            ),
            network = networkSettingsPreferenceManager.getConfig(),
            debugging = debuggingSettingsPreferenceManager.getConfig(),
            interaction = interactionSettingsPreferenceManager.getConfig(),
        )
    }

    override fun getConfigFlow(): Flow<GeneralSettings> = generalSettings

    fun reloadImportedDisplay(keys: Set<DisplayCoreSettingKey>) = displayCoreSettingsPreferenceManager.reloadImported(keys)

    @Synchronized
    fun loadSettings() {
        LegacyMail.loadPrefs(storageProvider.storage)
    }

    @Deprecated(message = "This only exists for collaboration with the K9 class")
    fun saveSettingsAsync() {
        coroutineScope.launch(backgroundDispatcher) {
            synchronized(this@DefaultGeneralSettingsManager) {
                val editor = storageProvider.createStorageEditor()
                LegacyMail.save(editor)
                if (!editor.commit()) logger.warn(TAG) { "Legacy settings could not be saved" }
            }
        }
    }

    override fun update(updater: (GeneralSettings) -> GeneralSettings) {
        val unchanged = synchronized(admissionLock) {
            val current = readConfig()
            val next = updater(current)
            if (next != current) admitConfig(next, current)
            next == current
        }
        if (unchanged) pendingWrites.scheduleFlush(coroutineScope, backgroundDispatcher)
    }

    override fun save(config: GeneralSettings) {
        synchronized(admissionLock) {
            admitConfig(config, previous = null)
        }
    }

    private fun admitConfig(config: GeneralSettings, previous: GeneralSettings?) {
        val display = config.display
        val oldDisplay = previous?.display
        val core = display.coreSettings
        if (core != displayCoreSettingsPreferenceManager.getConfig() && core != oldDisplay?.coreSettings) {
            displayCoreSettingsPreferenceManager.save(core)
        }
        saveChanged(privacySettingsPreferenceManager, previous?.privacy, config.privacy)
        saveChanged(notificationPreferenceManager, previous?.notification, config.notification)
        saveChanged(displayInboxSettingsPreferenceManager, oldDisplay?.inboxSettings, display.inboxSettings)
        val visual = display.visualSettings
        val oldVisual = oldDisplay?.visualSettings
        saveChanged(messageListPreferencesManager, oldVisual?.messageListSettings, visual.messageListSettings)
        if (oldVisual == null) {
            displayVisualSettingsPreferenceManager.saveVisualSettings(visual)
        } else if (visual.copy(messageListSettings = oldVisual.messageListSettings) != oldVisual) {
            displayVisualSettingsPreferenceManager.saveVisualSettingsChanges(oldVisual, visual)
        }
        saveChanged(displayMiscSettingsPreferenceManager, oldDisplay?.miscSettings, display.miscSettings)
        saveChanged(networkSettingsPreferenceManager, previous?.network, config.network)
        saveChanged(debuggingSettingsPreferenceManager, previous?.debugging, config.debugging)
        saveChanged(interactionSettingsPreferenceManager, previous?.interaction, config.interaction)
    }

    private fun <T : Any> saveChanged(manager: PreferenceManager<T>, previous: T?, next: T) {
        if (previous == null) {
            manager.save(next)
        } else if (previous != next) {
            manager.saveChanges(previous, next)
        }
    }
}
