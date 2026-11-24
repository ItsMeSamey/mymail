package app.smallthings.email.core.preference.display.coreSettings

import app.smallthings.email.core.preference.FixedSettingsPolicy

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangeSubscriber
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.core.preference.storage.getEnumOrDefault
import app.smallthings.email.core.preference.storage.putEnum

private const val TAG = "DefaultDisplayCoreSettingsPreferenceManager"

class DefaultDisplayCoreSettingsPreferenceManager(
    private val logger: Logger,
    private val storageProvider: StorageProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private var scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
) : DisplayCoreSettingsPreferenceManager, PreferenceChangeSubscriber {

    private val configState: MutableStateFlow<DisplayCoreSettings> = MutableStateFlow(value = loadConfig())
    private val writeMutex = Mutex()
    private val stateLock = Any()
    private var revision = 0L
    private var writePending = false

    init {
        preferenceChangeBroker.subscribe(this)
    }

    override fun getConfig(): DisplayCoreSettings = configState.value

    override fun getConfigFlow(): Flow<DisplayCoreSettings> = configState

    override fun save(config: DisplayCoreSettings) {
        val effective = FixedSettingsPolicy.normalize(config)
        val version = synchronized(stateLock) {
            val next = ++revision
            writePending = true
            configState.value = effective
            next
        }
        scope.launch(ioDispatcher) {
            writeMutex.withLock {
                storageProvider.withDisplayCoreWrite {
                    if (synchronized(stateLock) { revision == version }) {
                        try {
                            writeConfig(effective)
                        } finally {
                            synchronized(stateLock) {
                                if (revision == version) writePending = false
                            }
                        }
                    }
                }
            }
        }
    }

    private fun loadConfig(storage: Storage = storageProvider.storage): DisplayCoreSettings = DisplayCoreSettings(
        fixedMessageViewTheme = storage.getBoolean(
            DisplayCoreSettingKey.FixedMessageViewTheme.value,
            DISPLAY_SETTINGS_DEFAULT_FIXED_MESSAGE_VIEW_THEME,
        ),
        appTheme = storage.getEnumOrDefault(DisplayCoreSettingKey.Theme.value, DISPLAY_SETTINGS_DEFAULT_APP_THEME),
        messageViewTheme = storage.getEnumOrDefault(
            DisplayCoreSettingKey.MessageViewTheme.value,
            DISPLAY_SETTINGS_DEFAULT_MESSAGE_VIEW_THEME,
        ),
        messageComposeTheme = storage.getEnumOrDefault(
            DisplayCoreSettingKey.MessageComposeTheme.value,
            DISPLAY_SETTINGS_DEFAULT_MESSAGE_COMPOSE_THEME,
        ),
        appLanguage = storage.getStringOrDefault(
            DisplayCoreSettingKey.AppLanguage.value,
            DISPLAY_SETTINGS_DEFAULT_APP_LANGUAGE,
        ),
        splitViewMode = storage.getEnumOrDefault(
            DisplayCoreSettingKey.SplitViewMode.value,
            DISPLAY_SETTINGS_DEFAULT_SPLIT_VIEW_MODE,
        ),
    ).let { FixedSettingsPolicy.normalize(it) }

    private fun writeConfig(config: DisplayCoreSettings) {
        logger.debug(TAG) { "writeConfig() called with: config = $config" }
        val storageEditor = storageProvider.createStorageEditor()
        storageEditor.putEnum(DisplayCoreSettingKey.Theme.value, config.appTheme)
        storageEditor.putEnum(DisplayCoreSettingKey.MessageViewTheme.value, config.messageViewTheme)
        storageEditor.putEnum(
            DisplayCoreSettingKey.MessageComposeTheme.value,
            config.messageComposeTheme,
        )
        storageEditor.putBoolean(
            DisplayCoreSettingKey.FixedMessageViewTheme.value,
            config.fixedMessageViewTheme,
        )
        storageEditor.putString(DisplayCoreSettingKey.AppLanguage.value, config.appLanguage)
        storageEditor.putEnum(DisplayCoreSettingKey.SplitViewMode.value, config.splitViewMode)
        storageEditor.commit().also { commited ->
            logger.verbose(TAG) { "writeConfig: storageEditor.commit() resulted in: $commited" }
        }
    }

    override fun reloadImported(keys: Set<DisplayCoreSettingKey>) {
        val stored = loadConfig()
        synchronized(stateLock) {
            val local = configState.value
            val merged = if (writePending) stored.copy(
                appTheme = if (DisplayCoreSettingKey.Theme in keys) stored.appTheme else local.appTheme,
                appLanguage = if (DisplayCoreSettingKey.AppLanguage in keys) stored.appLanguage else local.appLanguage,
                splitViewMode = if (DisplayCoreSettingKey.SplitViewMode in keys) stored.splitViewMode else local.splitViewMode,
            ) else stored
            if (merged == stored) {
                revision++
                writePending = false
                configState.value = stored
            } else if (merged != local) {
                // The previous pending write lacks these imported properties.
                save(merged)
            }
        }
    }

    override fun receive(scope: PreferenceScope) {
        if (scope != PreferenceScope.ALL && scope != PreferenceScope.DISPLAY_CORE) return
        val version = synchronized(stateLock) { if (writePending) return else revision }
        val stored = loadConfig()
        synchronized(stateLock) {
            if (revision == version) configState.value = stored
        }
    }
}
