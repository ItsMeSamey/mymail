package app.smallthings.email.core.preference.display.visualSettings

import app.smallthings.email.core.preference.FixedSettingsPolicy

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
import kotlinx.coroutines.flow.update
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangeSubscriber
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.OrderedPreferenceWrites
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.core.preference.storage.getEnumOrDefault
import app.smallthings.email.core.preference.storage.putEnum

private const val TAG = "DefaultDisplayVisualSettingsPreferenceManager"

class DefaultDisplayVisualSettingsPreferenceManager(
    private val logger: Logger,
    private val storageProvider: StorageProvider,
    private val messageListPreferences: MessageListPreferencesManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
) : DisplayVisualSettingsPreferenceManager, PreferenceChangeSubscriber {

    init {
        preferenceChangeBroker.subscribe(this)
    }

    private val internalConfigState = MutableStateFlow(value = loadConfig())
    private val configState: StateFlow<DisplayVisualSettings> = combine(
        internalConfigState,
        messageListPreferences.getConfigFlow(),
    ) { config, messageListConfig ->
        config.copy(messageListSettings = messageListConfig)
    }.stateIn(scope = scope, started = SharingStarted.Eagerly, initialValue = internalConfigState.value)
    private val admissionLock = Any()
    private val writes = OrderedPreferenceWrites(scope, ioDispatcher)
    private val storage: Storage
        get() = storageProvider.storage

    override fun save(config: DisplayVisualSettings) = synchronized(admissionLock) {
        val effective = FixedSettingsPolicy.normalize(config)
        if (effective.messageListSettings != messageListPreferences.getConfig()) {
            messageListPreferences.save(effective.messageListSettings)
        }
        admitVisualSettings(effective)
    }

    override fun saveVisualSettings(config: DisplayVisualSettings) {
        synchronized(admissionLock) {
            admitVisualSettings(FixedSettingsPolicy.normalize(config))
        }
    }

    private fun admitVisualSettings(config: DisplayVisualSettings) {
        internalConfigState.update { config }
        writeConfig(config)
    }

    private fun loadConfig(): DisplayVisualSettings = DisplayVisualSettings(
        isUseMessageViewFixedWidthFont = storage.getBoolean(
            DisplayVisualSettingKey.MessageViewFixedWidthFont.value,
            DISPLAY_SETTINGS_DEFAULT_IS_USE_MESSAGE_VIEW_FIXED_WIDTH_FONT,
        ),
        isAutoFitWidth = storage.getBoolean(
            DisplayVisualSettingKey.AutoFitWidth.value,
            DISPLAY_SETTINGS_DEFAULT_IS_AUTO_FIT_WIDTH,
        ),
        animationPreference = storage.getEnumOrDefault(
            DisplayVisualSettingKey.Animation.value,
            DISPLAY_SETTINGS_DEFAULT_ANIMATION_PREFERENCE,
        ),
        bodyContentType = storage.getEnumOrDefault(
            DisplayVisualSettingKey.MessageViewBodyContentType.value,
            DISPLAY_SETTINGS_DEFAULT_BODY_CONTENT_TYPE,
        ),
        drawerExpandAllFolder = storage.getBoolean(
            DisplayVisualSettingKey.DrawerExpandAllFolder.value,
            DISPLAY_SETTINGS_DEFAULT_DRAWER_EXPAND_ALL_FOLDER,
        ),
        isMessageViewArchiveActionVisible = storage.getBoolean(
            DisplayVisualSettingKey.MessageViewArchiveActionVisible.value,
            DISPLAY_SETTINGS_DEFAULT_MESSAGE_VIEW_ARCHIVE_ACTION_VISIBLE,
        ),
        isMessageViewDeleteActionVisible = storage.getBoolean(
            DisplayVisualSettingKey.MessageViewDeleteActionVisible.value,
            DISPLAY_SETTINGS_DEFAULT_MESSAGE_VIEW_DELETE_ACTION_VISIBLE,
        ),
        isMessageViewMoveActionVisible = storage.getBoolean(
            DisplayVisualSettingKey.MessageViewMoveActionVisible.value,
            DISPLAY_SETTINGS_DEFAULT_MESSAGE_VIEW_MOVE_ACTION_VISIBLE,
        ),
        isMessageViewCopyActionVisible = storage.getBoolean(
            DisplayVisualSettingKey.MessageViewCopyActionVisible.value,
            DISPLAY_SETTINGS_DEFAULT_MESSAGE_VIEW_COPY_ACTION_VISIBLE,
        ),
        isMessageViewSpamActionVisible = storage.getBoolean(
            DisplayVisualSettingKey.MessageViewSpamActionVisible.value,
            DISPLAY_SETTINGS_DEFAULT_MESSAGE_VIEW_SPAM_ACTION_VISIBLE,
        ),
    ).let { FixedSettingsPolicy.normalize(it) }

    private fun writeConfig(config: DisplayVisualSettings) {
        logger.debug(TAG) { "writeConfig() called with: config = $config" }
        writes.enqueue {
            val storageEditor = storageProvider.createStorageEditor()
            storageEditor.putEnum(DisplayVisualSettingKey.Animation.value, config.animationPreference)
            storageEditor.putBoolean(
                DisplayVisualSettingKey.MessageViewFixedWidthFont.value,
                config.isUseMessageViewFixedWidthFont,
            )
            storageEditor.putBoolean(DisplayVisualSettingKey.AutoFitWidth.value, config.isAutoFitWidth)
            storageEditor.putEnum(DisplayVisualSettingKey.MessageViewBodyContentType.value, config.bodyContentType)
            storageEditor.putBoolean(
                DisplayVisualSettingKey.DrawerExpandAllFolder.value,
                config.drawerExpandAllFolder,
            )
            storageEditor.putBoolean(
                DisplayVisualSettingKey.MessageViewArchiveActionVisible.value,
                config.isMessageViewArchiveActionVisible,
            )
            storageEditor.putBoolean(
                DisplayVisualSettingKey.MessageViewDeleteActionVisible.value,
                config.isMessageViewDeleteActionVisible,
            )
            storageEditor.putBoolean(
                DisplayVisualSettingKey.MessageViewMoveActionVisible.value,
                config.isMessageViewMoveActionVisible,
            )
            storageEditor.putBoolean(
                DisplayVisualSettingKey.MessageViewCopyActionVisible.value,
                config.isMessageViewCopyActionVisible,
            )
            storageEditor.putBoolean(
                DisplayVisualSettingKey.MessageViewSpamActionVisible.value,
                config.isMessageViewSpamActionVisible,
            )
            storageEditor.commit().also { commited ->
                logger.verbose(TAG) { "writeConfig: storageEditor.commit() resulted in: $commited" }
            }
        }
    }

    override fun getConfig(): DisplayVisualSettings = internalConfigState.value.copy(
        messageListSettings = messageListPreferences.getConfig(),
    )

    override fun getConfigFlow(): Flow<DisplayVisualSettings> = configState

    override fun receive(scope: PreferenceScope) {
        synchronized(admissionLock) {
            // The admitted value is newer than a reload from storage while its write is pending.
            if (writes.hasPendingWrites) return
            if (scope == PreferenceScope.ALL || scope == PreferenceScope.DISPLAY_VISUAL) {
                internalConfigState.update { loadConfig() }
            }
        }
    }
}
