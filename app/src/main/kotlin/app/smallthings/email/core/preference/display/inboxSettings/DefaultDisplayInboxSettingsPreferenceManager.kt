package app.smallthings.email.core.preference.display.inboxSettings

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

class DefaultDisplayInboxSettingsPreferenceManager(
    logger: Logger,
    storageProvider: StorageProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private var scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
    private val writes: PendingPreferenceWrites = PendingPreferenceWrites(storageProvider, logger),
) : DisplayInboxSettingsPreferenceManager, PreferenceChangeSubscriber {

    private val configState: MutableStateFlow<DisplayInboxSettings> = MutableStateFlow(value = loadConfig())
    private val admissionLock = Any()

    init {
        preferenceChangeBroker.subscribe(this)
    }

    override fun getConfig(): DisplayInboxSettings = configState.value

    override fun getConfigFlow(): Flow<DisplayInboxSettings> = configState

    override fun save(config: DisplayInboxSettings) = synchronized(admissionLock) {
        admit(loadConfig(), config)
    }

    override fun saveChanges(previous: DisplayInboxSettings, next: DisplayInboxSettings) =
        synchronized(admissionLock) { admit(previous, next) }

    private fun admit(previous: DisplayInboxSettings, next: DisplayInboxSettings) {
        writes.admit(previous, next, ::encode, fixedInboxKeys)
        configState.value = loadConfig()
        writes.scheduleFlush(scope, ioDispatcher)
    }

    private fun encode(storageEditor: StorageEditor, config: DisplayInboxSettings) {
        storageEditor.putBoolean(
            DisplayInboxSettingKey.MessageListSenderAboveSubject.value,
            config.isMessageListSenderAboveSubject,
        )
        storageEditor.putBoolean(
            DisplayInboxSettingKey.ThreadViewEnabled.value,
            config.isThreadedViewEnabled,
        )
        fixedInboxKeys.forEach { key -> storageEditor.putBoolean(key, true) }
    }

    private fun loadConfig(storage: Storage = writes.snapshot()): DisplayInboxSettings = DisplayInboxSettings(
        isThreadedViewEnabled = storage.getBoolean(
            DisplayInboxSettingKey.ThreadViewEnabled.value,
            DISPLAY_SETTINGS_DEFAULT_IS_THREAD_VIEW_ENABLED,
        ),
        isMessageListSenderAboveSubject = storage.getBoolean(
            DisplayInboxSettingKey.MessageListSenderAboveSubject.value,
            DISPLAY_SETTINGS_DEFAULT_IS_MESSAGE_LIST_SENDER_ABOVE_SUBJECT,
        ),
    )

    override fun receive(scope: PreferenceScope) {
        if (scope != PreferenceScope.ALL && scope != PreferenceScope.DISPLAY_INBOX) return
        writes.refreshCommitted()
        synchronized(admissionLock) {
            configState.value = loadConfig()
        }
    }
}
