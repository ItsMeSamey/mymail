package app.smallthings.email.core.preference.display.miscSettings

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangeSubscriber
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.PendingPreferenceWrites
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider

class DefaultDisplayMiscSettingsPreferenceManager(
    logger: Logger,
    storageProvider: StorageProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private var scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
    private val writes: PendingPreferenceWrites = PendingPreferenceWrites(storageProvider, logger),
) : DisplayMiscSettingsPreferenceManager, PreferenceChangeSubscriber {

    private val configState: MutableStateFlow<DisplayMiscSettings> = MutableStateFlow(value = loadConfig())
    private val admissionLock = Any()

    init {
        preferenceChangeBroker.subscribe(this)
    }
    override fun save(config: DisplayMiscSettings) = synchronized(admissionLock) {
        admit(loadConfig(), config)
    }

    override fun saveChanges(previous: DisplayMiscSettings, next: DisplayMiscSettings) =
        synchronized(admissionLock) { admit(previous, next) }

    private fun admit(previous: DisplayMiscSettings, next: DisplayMiscSettings) {
        writes.admit(previous, next, ::encode, emptySet())
        configState.value = loadConfig()
        writes.scheduleFlush(scope, ioDispatcher)
    }

    private fun encode(storageEditor: StorageEditor, config: DisplayMiscSettings) {
        storageEditor.putBoolean(
            DisplayMiscSettingKey.ShouldShowSetupArchiveFolderDialog.value,
            config.shouldShowSetupArchiveFolderDialog,
        )
        storageEditor.putBoolean(DisplayMiscSettingKey.ShowRecentChanges.value, config.showRecentChanges)
    }

    override fun getConfig(): DisplayMiscSettings = configState.value

    override fun getConfigFlow(): Flow<DisplayMiscSettings> = configState

    private fun loadConfig(storage: Storage = writes.snapshot()): DisplayMiscSettings = DisplayMiscSettings(
        showRecentChanges = storage.getBoolean(
            DisplayMiscSettingKey.ShowRecentChanges.value,
            DISPLAY_SETTINGS_DEFAULT_SHOW_RECENT_CHANGES,
        ),
        shouldShowSetupArchiveFolderDialog = storage.getBoolean(
            DisplayMiscSettingKey.ShouldShowSetupArchiveFolderDialog.value,
            DISPLAY_SETTINGS_DEFAULT_SHOULD_SHOW_SETUP_ARCHIVE_FOLDER_DIALOG,
        ),
    )

    override fun receive(scope: PreferenceScope) {
        if (scope != PreferenceScope.ALL && scope != PreferenceScope.DISPLAY_MISC) return
        writes.refreshCommitted()
        synchronized(admissionLock) {
            configState.value = loadConfig()
        }
    }
}
