package app.smallthings.email.core.preference.display.inboxSettings

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.preference.FixedSettingsPolicy
import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangeSubscriber
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.OrderedPreferenceWrites
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider

private const val TAG = "DefaultDisplayInboxSettingsPreferenceManager"

class DefaultDisplayInboxSettingsPreferenceManager(
    private val logger: Logger,
    private val storageProvider: StorageProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private var scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
) : DisplayInboxSettingsPreferenceManager, PreferenceChangeSubscriber {

    init {
        preferenceChangeBroker.subscribe(this)
    }
    private val configState: MutableStateFlow<DisplayInboxSettings> = MutableStateFlow(value = loadConfig())
    private val admissionLock = Any()
    private val writes = OrderedPreferenceWrites(scope, ioDispatcher)
    private val storage: Storage
        get() = storageProvider.storage

    override fun getConfig(): DisplayInboxSettings = configState.value

    override fun getConfigFlow(): Flow<DisplayInboxSettings> = configState

    override fun save(config: DisplayInboxSettings) = synchronized(admissionLock) {
        val effective = FixedSettingsPolicy.normalize(config)
        logger.debug(TAG) { "save() called with: config = $effective" }
        configState.update { effective }
        writeConfig(effective)
    }

    private fun loadConfig(): DisplayInboxSettings = DisplayInboxSettings(
        isShowUnifiedInbox = storage.getBoolean(
            DisplayInboxSettingKey.ShowUnifiedInbox.value,
            DISPLAY_SETTINGS_DEFAULT_IS_SHOW_UNIFIED_INBOX,
        ),
        isShowComposeButtonOnMessageList = storage.getBoolean(
            DisplayInboxSettingKey.ShowComposeButtonOnMessageList.value,
            DISPLAY_SETTINGS_DEFAULT_IS_SHOW_COMPOSE_BUTTON_ON_MESSAGE_LIST,
        ),
        isThreadedViewEnabled = storage.getBoolean(
            DisplayInboxSettingKey.ThreadViewEnabled.value,
            DISPLAY_SETTINGS_DEFAULT_IS_THREAD_VIEW_ENABLED,
        ),
        isShowStarredCount = storage.getBoolean(
            DisplayInboxSettingKey.ShowStarCount.value,
            DISPLAY_SETTINGS_DEFAULT_IS_SHOW_STAR_COUNT,
        ),
        isShowMessageListStars = storage.getBoolean(
            DisplayInboxSettingKey.ShowMessageListStars.value,
            DISPLAY_SETTINGS_DEFAULT_IS_SHOW_MESSAGE_LIST_STAR,
        ),
        isMessageListSenderAboveSubject = storage.getBoolean(
            DisplayInboxSettingKey.MessageListSenderAboveSubject.value,
            DISPLAY_SETTINGS_DEFAULT_IS_MESSAGE_LIST_SENDER_ABOVE_SUBJECT,
        ),
    ).let { FixedSettingsPolicy.normalize(it) }

    private fun writeConfig(config: DisplayInboxSettings) {
        logger.debug(TAG) { "writeConfig() called with: config = $config" }
        writes.enqueue {
            val storageEditor = storageProvider.createStorageEditor()
            storageEditor.putBoolean(
                DisplayInboxSettingKey.MessageListSenderAboveSubject.value,
                config.isMessageListSenderAboveSubject,
            )
            storageEditor.putBoolean(
                DisplayInboxSettingKey.ShowMessageListStars.value,
                config.isShowMessageListStars,
            )
            storageEditor.putBoolean(
                DisplayInboxSettingKey.ShowComposeButtonOnMessageList.value,
                config.isShowComposeButtonOnMessageList,
            )
            storageEditor.putBoolean(
                DisplayInboxSettingKey.ThreadViewEnabled.value,
                config.isThreadedViewEnabled,
            )
            storageEditor.putBoolean(DisplayInboxSettingKey.ShowUnifiedInbox.value, config.isShowUnifiedInbox)
            storageEditor.putBoolean(DisplayInboxSettingKey.ShowStarCount.value, config.isShowStarredCount)
            storageEditor.commit().also { commited ->
                logger.verbose(TAG) { "writeConfig: storageEditor.commit() resulted in: $commited" }
            }
        }
    }

    override fun receive(scope: PreferenceScope) {
        synchronized(admissionLock) {
            // The admitted value is newer than a reload from storage while its write is pending.
            if (writes.hasPendingWrites) return
            if (scope == PreferenceScope.ALL || scope == PreferenceScope.DISPLAY_INBOX) {
                configState.update { loadConfig() }
            }
        }
    }
}
