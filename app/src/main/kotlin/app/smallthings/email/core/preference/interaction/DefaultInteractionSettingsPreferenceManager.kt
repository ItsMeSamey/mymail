package app.smallthings.email.core.preference.interaction

import app.smallthings.email.core.preference.FixedSettingsPolicy

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.common.action.SwipeActions
import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangeSubscriber
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.PendingPreferenceWrites
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageEditor
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.core.preference.storage.getEnumOrDefault
import app.smallthings.email.core.preference.storage.putEnum

class DefaultInteractionSettingsPreferenceManager(
    logger: Logger,
    storageProvider: StorageProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private var scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
    private val writes: PendingPreferenceWrites = PendingPreferenceWrites(storageProvider, logger),
) : InteractionSettingsPreferenceManager, PreferenceChangeSubscriber {

    private val configState: MutableStateFlow<InteractionSettings> = MutableStateFlow(value = loadConfig())
    private val policyKeys = FixedSettingsPolicy.storageValues(isDebugBuild = false).keys
    private val admissionLock = Any()

    init {
        preferenceChangeBroker.subscribe(this)
    }


    override fun getConfig(): InteractionSettings = configState.value
    override fun getConfigFlow(): Flow<InteractionSettings> = configState

    override fun save(config: InteractionSettings) = synchronized(admissionLock) {
        admit(loadConfig(), config)
    }

    override fun saveChanges(previous: InteractionSettings, next: InteractionSettings) =
        synchronized(admissionLock) { admit(previous, next) }

    private fun admit(previous: InteractionSettings, next: InteractionSettings) {
        writes.admit(normalize(previous), normalize(next), ::encode, policyKeys)
        configState.value = loadConfig()
        writes.scheduleFlush(scope, ioDispatcher)
    }

    override fun updateChoice(key: InteractionSettingKey, update: (InteractionSettings) -> InteractionSettings) {
        require(key in WHEEL_CHOICES)
        synchronized(admissionLock) {
            val snapshot = writes.snapshot()
            val current = loadConfig(snapshot)
            val next = update(current)
            if (next != current) {
                writes.admitChoiceIfCurrent(key.value, snapshot.getStringOrNull(key.value), next, ::encode)
            }
            configState.value = loadConfig()
        }
        writes.scheduleFlush(scope, ioDispatcher)
    }

    private fun normalize(value: InteractionSettings): InteractionSettings = FixedSettingsPolicy.normalize(value)

    private fun encode(storageEditor: StorageEditor, config: InteractionSettings) {
        storageEditor.putBoolean(
            InteractionSettingKey.UseVolumeKeysForNavigation.value,
            config.useVolumeKeysForNavigation,
        )
        storageEditor.putString(
            InteractionSettingKey.MessageViewPostDeleteAction.value,
            config.messageViewPostRemoveNavigation,
        )
        storageEditor.putEnum(
            InteractionSettingKey.MessageViewPostMarkAsRead.value,
            config.messageViewPostMarkAsUnreadNavigation,
        )
        storageEditor.putEnum(InteractionSettingKey.ReaderReplyForwardMode.value, config.readerReplyForwardMode)
        storageEditor.putEnum(InteractionSettingKey.SwipeActionLeft.value, config.swipeActions.leftAction)
        storageEditor.putEnum(InteractionSettingKey.SwipeActionRight.value, config.swipeActions.rightAction)
        storageEditor.putBoolean(InteractionSettingKey.ConfirmDelete.value, config.isConfirmDelete)
        storageEditor.putBoolean(
            InteractionSettingKey.ConfirmDiscardMessage.value,
            config.isConfirmDiscardMessage,
        )
        storageEditor.putBoolean(
            InteractionSettingKey.ConfirmDeleteStarred.value,
            config.isConfirmDeleteStarred,
        )
        storageEditor.putBoolean(InteractionSettingKey.ConfirmSpam.value, config.isConfirmSpam)
        storageEditor.putBoolean(
            InteractionSettingKey.ConfirmDeleteFromNotification.value,
            config.isConfirmDeleteFromNotification,
        )
        storageEditor.putBoolean(InteractionSettingKey.ConfirmMarkAllRead.value, config.isConfirmMarkAllRead)
    }

    private fun loadConfig(storage: Storage = writes.snapshot()): InteractionSettings = InteractionSettings(
        useVolumeKeysForNavigation = storage.getBoolean(
            InteractionSettingKey.UseVolumeKeysForNavigation.value,
            INTERACTION_SETTINGS_DEFAULT_USE_VOLUME_KEYS_NAVIGATION,
        ),
        messageViewPostRemoveNavigation = storage.getStringOrDefault(
            InteractionSettingKey.MessageViewPostDeleteAction.value,
            INTERACTION_SETTINGS_DEFAULT_MESSAGE_VIEW_POST_REMOVE_NAVIGATION,
        ),
        messageViewPostMarkAsUnreadNavigation = storage.getEnumOrDefault(
            InteractionSettingKey.MessageViewPostMarkAsRead.value,
            INTERACTION_SETTINGS_DEFAULT_MESSAGE_VIEW_POST_MARK_AS_UNREAD_NAVIGATION,
        ),
        readerReplyForwardMode = ReaderReplyForwardMode.fromValue(
            storage.getStringOrNull(InteractionSettingKey.ReaderReplyForwardMode.value),
        ) ?: ReaderReplyForwardMode.Menu,
        swipeActions = SwipeActions(
            leftAction = storage.getEnumOrDefault(
                key = InteractionSettingKey.SwipeActionLeft.value,
                default = INTERACTION_SETTINGS_DEFAULT_SWIPE_ACTION.leftAction,
            ),
            rightAction = storage.getEnumOrDefault(
                key = InteractionSettingKey.SwipeActionRight.value,
                default = INTERACTION_SETTINGS_DEFAULT_SWIPE_ACTION.rightAction,
            ),
        ),
        isConfirmDelete = storage.getBoolean(
            InteractionSettingKey.ConfirmDelete.value,
            INTERACTION_SETTINGS_DEFAULT_CONFIRM_DELETE,
        ),
        isConfirmDeleteStarred = storage.getBoolean(
            InteractionSettingKey.ConfirmDeleteStarred.value,
            INTERACTION_SETTINGS_DEFAULT_CONFIRM_DELETE_STARRED,
        ),
        isConfirmDeleteFromNotification = storage.getBoolean(
            InteractionSettingKey.ConfirmDeleteFromNotification.value,
            INTERACTION_SETTINGS_DEFAULT_CONFIRM_DELETE_FROM_NOTIFICATION,
        ),
        isConfirmSpam = storage.getBoolean(
            InteractionSettingKey.ConfirmSpam.value,
            INTERACTION_SETTINGS_DEFAULT_CONFIRM_SPAM,
        ),
        isConfirmDiscardMessage = storage.getBoolean(
            InteractionSettingKey.ConfirmDiscardMessage.value,
            INTERACTION_SETTINGS_DEFAULT_CONFIRM_DISCARD_MESSAGE,
        ),
        isConfirmMarkAllRead = storage.getBoolean(
            InteractionSettingKey.ConfirmMarkAllRead.value,
            INTERACTION_SETTINGS_DEFAULT_CONFIRM_MARK_ALL_READ,
        ),
    ).let { FixedSettingsPolicy.normalize(it) }

    override fun receive(scope: PreferenceScope) {
        if (scope != PreferenceScope.ALL && scope != PreferenceScope.INTERACTION) return
        writes.refreshCommitted()
        synchronized(admissionLock) {
            configState.value = loadConfig()
        }
    }
}

private val WHEEL_CHOICES = setOf(
    InteractionSettingKey.MessageViewPostDeleteAction,
    InteractionSettingKey.MessageViewPostMarkAsRead,
    InteractionSettingKey.ReaderReplyForwardMode,
    InteractionSettingKey.SwipeActionLeft,
    InteractionSettingKey.SwipeActionRight,
)
