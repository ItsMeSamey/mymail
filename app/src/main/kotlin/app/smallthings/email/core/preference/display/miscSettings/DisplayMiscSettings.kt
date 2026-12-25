package app.smallthings.email.core.preference.display.miscSettings

import app.smallthings.email.core.preference.PendingPreferenceWrites
import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangeSubscriber
import app.smallthings.email.core.preference.PreferenceManager
import app.smallthings.email.core.preference.PreferencePort
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import net.thunderbird.components.core.logging.Logger

const val DISPLAY_SETTINGS_DEFAULT_SHOW_RECENT_CHANGES = true
const val DISPLAY_SETTINGS_DEFAULT_SHOULD_SHOW_SETUP_ARCHIVE_FOLDER_DIALOG = true

data class DisplayMiscSettings(
    val showRecentChanges: Boolean = DISPLAY_SETTINGS_DEFAULT_SHOW_RECENT_CHANGES,
    val shouldShowSetupArchiveFolderDialog: Boolean = DISPLAY_SETTINGS_DEFAULT_SHOULD_SHOW_SETUP_ARCHIVE_FOLDER_DIALOG,
)

class DefaultDisplayMiscSettingsPreferenceManager(
    logger: Logger,
    storageProvider: StorageProvider,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
    private val writes: PendingPreferenceWrites = PendingPreferenceWrites(storageProvider, logger),
) : DisplayMiscSettingsPreferenceManager, PreferenceChangeSubscriber {

    private val configState: MutableStateFlow<DisplayMiscSettings> = MutableStateFlow(value = loadConfig())

    private val port = PreferencePort(
        PreferenceScope.DISPLAY_MISC, writes, scope, ioDispatcher,
        configState, ::loadConfig, ::encode,
    )

    init { preferenceChangeBroker.subscribe(this) }
    override fun save(config: DisplayMiscSettings) = port.save(config)
    override fun saveChanges(previous: DisplayMiscSettings, next: DisplayMiscSettings) = port.saveChanges(previous, next)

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

    override fun receive(scope: PreferenceScope) = port.receive(scope)
}

enum class DisplayMiscSettingKey(val value: String) {

    ShowRecentChanges("showRecentChanges"),
    ShouldShowSetupArchiveFolderDialog("shouldShowSetupArchiveFolderDialog"),
}

interface DisplayMiscSettingsPreferenceManager : PreferenceManager<DisplayMiscSettings>
