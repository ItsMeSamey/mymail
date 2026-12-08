package app.smallthings.email.core.preference.display.coreSettings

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
        val version = synchronized(stateLock) {
            val next = ++revision
            writePending = true
            configState.value = config
            next
        }
        scope.launch(ioDispatcher) {
            writeMutex.withLock {
                storageProvider.withDisplayCoreWrite {
                    if (synchronized(stateLock) { revision == version }) {
                        try {
                            writeConfig(config)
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

    private fun loadConfig(): DisplayCoreSettings = DisplayCoreSettings(
        appTheme = storageProvider.storage.getEnumOrDefault(DisplayCoreSettingKey.Theme.value, DISPLAY_SETTINGS_DEFAULT_APP_THEME),
    )

    private fun writeConfig(config: DisplayCoreSettings) {
        logger.debug(TAG) { "writeConfig() called with: config = $config" }
        val storageEditor = storageProvider.createStorageEditor()
        storageEditor.putEnum(DisplayCoreSettingKey.Theme.value, config.appTheme)
        writeFixedDisplayCoreValues(storageEditor::putString)
        storageEditor.commit().also { commited ->
            logger.verbose(TAG) { "writeConfig: storageEditor.commit() resulted in: $commited" }
        }
    }

    override fun reloadImported(keys: Set<DisplayCoreSettingKey>) {
        val stored = loadConfig()
        synchronized(stateLock) {
            // An import omitting the theme cannot cancel an uncommitted choice of a different theme.
            if (!writePending || DisplayCoreSettingKey.Theme in keys || configState.value == stored) {
                revision++
                writePending = false
                configState.value = stored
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
