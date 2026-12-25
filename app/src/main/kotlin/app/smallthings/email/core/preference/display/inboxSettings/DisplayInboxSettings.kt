package app.smallthings.email.core.preference.display.inboxSettings

import app.smallthings.email.core.preference.FixedSettingsPolicy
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

const val DISPLAY_SETTINGS_DEFAULT_IS_SHOW_UNIFIED_INBOX = true
const val DISPLAY_SETTINGS_DEFAULT_IS_SHOW_STAR_COUNT = true
const val DISPLAY_SETTINGS_DEFAULT_IS_SHOW_MESSAGE_LIST_STAR = true
const val DISPLAY_SETTINGS_DEFAULT_IS_MESSAGE_LIST_SENDER_ABOVE_SUBJECT = false
const val DISPLAY_SETTINGS_DEFAULT_IS_SHOW_COMPOSE_BUTTON_ON_MESSAGE_LIST = true
const val DISPLAY_SETTINGS_DEFAULT_IS_THREAD_VIEW_ENABLED = true

// Retain the historical wire entries without making them configurable presentation state.
internal val fixedInboxKeys = setOf(
    DisplayInboxSettingKey.ShowComposeButtonOnMessageList.value,
    DisplayInboxSettingKey.ShowStarCount.value,
    DisplayInboxSettingKey.ShowMessageListStars.value,
)

data class DisplayInboxSettings(
    val isMessageListSenderAboveSubject: Boolean = DISPLAY_SETTINGS_DEFAULT_IS_MESSAGE_LIST_SENDER_ABOVE_SUBJECT,
    val isThreadedViewEnabled: Boolean = DISPLAY_SETTINGS_DEFAULT_IS_THREAD_VIEW_ENABLED,
)

class DefaultDisplayInboxSettingsPreferenceManager(
    logger: Logger,
    storageProvider: StorageProvider,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
    private val writes: PendingPreferenceWrites = PendingPreferenceWrites(storageProvider, logger),
) : DisplayInboxSettingsPreferenceManager, PreferenceChangeSubscriber {

    private val configState: MutableStateFlow<DisplayInboxSettings> = MutableStateFlow(value = loadConfig())

    private val port = PreferencePort(
        PreferenceScope.DISPLAY_INBOX, writes, scope, ioDispatcher,
        configState, ::loadConfig, ::encode, fixedInboxKeys,
    )

    init { preferenceChangeBroker.subscribe(this) }

    override fun getConfig(): DisplayInboxSettings = configState.value

    override fun getConfigFlow(): Flow<DisplayInboxSettings> = configState

    override fun save(config: DisplayInboxSettings) = port.save(config)
    override fun saveChanges(previous: DisplayInboxSettings, next: DisplayInboxSettings) = port.saveChanges(previous, next)

    private fun encode(storageEditor: StorageEditor, config: DisplayInboxSettings) {
        storageEditor.putBoolean(
            DisplayInboxSettingKey.MessageListSenderAboveSubject.value,
            config.isMessageListSenderAboveSubject,
        )
        storageEditor.putBoolean(
            DisplayInboxSettingKey.ThreadViewEnabled.value,
            config.isThreadedViewEnabled,
        )
        fixedInboxKeys.forEach { key -> FixedSettingsPolicy.record(storageEditor, key) }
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

    override fun receive(scope: PreferenceScope) = port.receive(scope)
}

enum class DisplayInboxSettingKey(val value: String) {

    MessageListSenderAboveSubject("messageListSenderAboveSubject"),
    ShowComposeButtonOnMessageList("showComposeButtonOnMessageList"),
    ShowMessageListStars("messageListStars"),
    ShowStarCount("showStarredCount"),
    ThreadViewEnabled("isThreadedViewEnabled"),
}

interface DisplayInboxSettingsPreferenceManager : PreferenceManager<DisplayInboxSettings>
