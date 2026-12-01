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
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangeSubscriber
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.PendingPreferenceWrites
import app.smallthings.email.core.preference.display.visualSettings.message.list.DisplayMessageListSettings
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.core.preference.storage.getEnumOrDefault
import app.smallthings.email.core.preference.storage.putEnum

class DefaultDisplayVisualSettingsPreferenceManager(
    logger: Logger,
    storageProvider: StorageProvider,
    private val messageListPreferences: MessageListPreferencesManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob()),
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
    private val admissionLock = Any()

    init {
        preferenceChangeBroker.subscribe(this)
    }

    override fun save(config: DisplayVisualSettings) = synchronized(admissionLock) {
        messageListPreferences.save(config.messageListSettings)
        admit(loadConfig(), config)
    }

    override fun saveChanges(previous: DisplayVisualSettings, next: DisplayVisualSettings) =
        synchronized(admissionLock) {
            saveMessageListChanges(previous.messageListSettings, next.messageListSettings)
            admit(previous, next)
        }

    override fun saveVisualSettings(config: DisplayVisualSettings) = synchronized(admissionLock) {
        admit(loadConfig(), config)
    }

    override fun saveVisualSettingsChanges(previous: DisplayVisualSettings, next: DisplayVisualSettings) =
        synchronized(admissionLock) { admit(previous, next) }

    private fun saveMessageListChanges(previous: DisplayMessageListSettings, next: DisplayMessageListSettings) {
        if (previous != next) messageListPreferences.saveChanges(previous, next)
    }

    private fun admit(previous: DisplayVisualSettings, next: DisplayVisualSettings) {
        writes.admit(normalize(previous), normalize(next), ::encode, policyKeys)
        internalConfigState.value = loadConfig()
        writes.scheduleFlush(scope, ioDispatcher)
    }

    private fun normalize(value: DisplayVisualSettings): DisplayVisualSettings = FixedSettingsPolicy.normalize(value)

    private fun encode(storageEditor: StorageEditor, config: DisplayVisualSettings) {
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
    }

    private fun loadConfig(storage: Storage = writes.snapshot()): DisplayVisualSettings = DisplayVisualSettings(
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

    override fun getConfig(): DisplayVisualSettings = internalConfigState.value.copy(
        messageListSettings = messageListPreferences.getConfig(),
    )

    override fun getConfigFlow(): Flow<DisplayVisualSettings> = configState

    override fun receive(scope: PreferenceScope) {
        if (scope != PreferenceScope.ALL && scope != PreferenceScope.DISPLAY_VISUAL) return
        writes.refreshCommitted()
        synchronized(admissionLock) {
            internalConfigState.value = loadConfig()
        }
    }
}
