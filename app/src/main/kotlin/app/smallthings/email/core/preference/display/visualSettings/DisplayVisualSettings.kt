package app.smallthings.email.core.preference.display.visualSettings

import app.smallthings.email.core.preference.FixedSettingsPolicy
import app.smallthings.email.core.preference.PendingPreferenceWrites
import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangeSubscriber
import app.smallthings.email.core.preference.PreferenceManager
import app.smallthings.email.core.preference.PreferencePort
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.display.visualSettings.message.list.DisplayMessageListSettings
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import net.thunderbird.components.core.logging.Logger

const val DISPLAY_SETTINGS_DEFAULT_IS_USE_MESSAGE_VIEW_FIXED_WIDTH_FONT = false
const val DISPLAY_SETTINGS_DEFAULT_IS_AUTO_FIT_WIDTH = true
const val DISPLAY_SETTINGS_DEFAULT_DRAWER_EXPAND_ALL_FOLDER = false

data class DisplayVisualSettings(
    val isAutoFitWidth: Boolean = DISPLAY_SETTINGS_DEFAULT_IS_AUTO_FIT_WIDTH,
    val drawerExpandAllFolder: Boolean = DISPLAY_SETTINGS_DEFAULT_DRAWER_EXPAND_ALL_FOLDER,
    val messageListSettings: DisplayMessageListSettings = DisplayMessageListSettings(),
)

class DefaultDisplayVisualSettingsPreferenceManager(
    logger: Logger,
    storageProvider: StorageProvider,
    private val messageListPreferences: MessageListPreferencesManager,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
    private val writes: PendingPreferenceWrites = PendingPreferenceWrites(storageProvider, logger),
) : DisplayVisualSettingsPreferenceManager, PreferenceChangeSubscriber {

    private val internalConfigState = MutableStateFlow(value = loadConfig())
    private val configState: StateFlow<DisplayVisualSettings> = combine(
        internalConfigState,
        messageListPreferences.getConfigFlow(),
    ) { config, messageListConfig ->
        config.copy(messageListSettings = messageListConfig)
    }.stateIn(scope = scope, started = SharingStarted.Eagerly, initialValue = internalConfigState.value)
    private val policyKeys = FixedSettingsPolicy.storageValues(isDebugBuild = false).keys

    private val port = PreferencePort(
        PreferenceScope.DISPLAY_VISUAL, writes, scope, ioDispatcher,
        internalConfigState, ::loadConfig, ::encode, policyKeys,
    )

    init { preferenceChangeBroker.subscribe(this) }

    override fun save(config: DisplayVisualSettings) = synchronized(port) {
        messageListPreferences.save(config.messageListSettings)
        port.save(config)
    }

    override fun saveChanges(previous: DisplayVisualSettings, next: DisplayVisualSettings) =
        synchronized(port) {
            saveMessageListChanges(previous.messageListSettings, next.messageListSettings)
            port.saveChanges(previous, next)
        }

    override fun saveVisualSettings(config: DisplayVisualSettings) = port.save(config)

    override fun saveVisualSettingsChanges(previous: DisplayVisualSettings, next: DisplayVisualSettings) =
        port.saveChanges(previous, next)

    private fun saveMessageListChanges(previous: DisplayMessageListSettings, next: DisplayMessageListSettings) {
        if (previous != next) messageListPreferences.saveChanges(previous, next)
    }

    private fun encode(storageEditor: StorageEditor, config: DisplayVisualSettings) {
        FixedSettingsPolicy.record(storageEditor, DisplayVisualSettingKey.Animation.value)
        FixedSettingsPolicy.record(storageEditor, DisplayVisualSettingKey.MessageViewFixedWidthFont.value)
        storageEditor.putBoolean(DisplayVisualSettingKey.AutoFitWidth.value, config.isAutoFitWidth)
        FixedSettingsPolicy.record(storageEditor, DisplayVisualSettingKey.MessageViewBodyContentType.value)
        storageEditor.putBoolean(
            DisplayVisualSettingKey.DrawerExpandAllFolder.value,
            config.drawerExpandAllFolder,
        )
        FixedSettingsPolicy.readerShortcutValues.forEach { (key, value) -> storageEditor.putBoolean(key, value) }
    }

    private fun loadConfig(storage: Storage = writes.snapshot()): DisplayVisualSettings = DisplayVisualSettings(
        isAutoFitWidth = storage.getBoolean(
            DisplayVisualSettingKey.AutoFitWidth.value,
            DISPLAY_SETTINGS_DEFAULT_IS_AUTO_FIT_WIDTH,
        ),
        drawerExpandAllFolder = storage.getBoolean(
            DisplayVisualSettingKey.DrawerExpandAllFolder.value,
            DISPLAY_SETTINGS_DEFAULT_DRAWER_EXPAND_ALL_FOLDER,
        ),
    )

    override fun getConfig(): DisplayVisualSettings = internalConfigState.value.copy(
        messageListSettings = messageListPreferences.getConfig(),
    )

    override fun getConfigFlow(): Flow<DisplayVisualSettings> = configState

    override fun receive(scope: PreferenceScope) = port.receive(scope)
}

enum class DisplayVisualSettingKey(val value: String) {

    Animation("animations"),
    MessageViewFixedWidthFont("messageViewFixedWidthFont"),
    AutoFitWidth("autofitWidth"),
    MessageViewBodyContentType("messageViewBodyContentType"),
    DrawerExpandAllFolder("drawerExpandAllFolder"),
}

interface DisplayVisualSettingsPreferenceManager : PreferenceManager<DisplayVisualSettings> {
    /** Saves the visual values without replacing separately stored message-list preferences. */
    fun saveVisualSettings(config: DisplayVisualSettings)

    /** Applies only the changed visual keys; nested message-list preferences have their own writer. */
    fun saveVisualSettingsChanges(previous: DisplayVisualSettings, next: DisplayVisualSettings) = saveVisualSettings(next)
}
