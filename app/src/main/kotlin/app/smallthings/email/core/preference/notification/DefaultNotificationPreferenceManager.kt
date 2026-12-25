package app.smallthings.email.core.preference.notification

import app.smallthings.email.core.common.notification.NotificationActionTokens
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
import app.smallthings.email.core.preference.storage.getEnumOrDefault
import app.smallthings.email.core.preference.storage.putEnum
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import net.thunderbird.components.core.logging.Logger

class DefaultNotificationPreferenceManager(
    logger: Logger,
    storageProvider: StorageProvider,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
    private val writes: PendingPreferenceWrites = PendingPreferenceWrites(storageProvider, logger),
) : NotificationPreferenceManager, PreferenceChangeSubscriber {

    private val policyKeys = FixedSettingsPolicy.storageValues(isDebugBuild = false).keys

    private val configState = MutableStateFlow(value = loadConfig())

    private val port = PreferencePort(
        PreferenceScope.NOTIFICATION, writes, scope, ioDispatcher,
        configState, ::loadConfig, ::encode, policyKeys, ::normalize,
    )

    init { preferenceChangeBroker.subscribe(this) }

    private fun loadConfig(storage: Storage = writes.snapshot()): NotificationPreference {
        val notificationQuickDeleteBehaviour = storage.getEnumOrDefault(
            key = NotificationSettingKey.NotificationQuickDeleteBehaviour.value,
            default = NOTIFICATION_PREFERENCE_DEFAULT_QUICK_DELETE_BEHAVIOUR,
        )

        return NotificationPreference(
            isQuietTimeEnabled = storage.getBoolean(
                key = NotificationSettingKey.QuietTimeEnabled.value,
                defValue = NOTIFICATION_PREFERENCE_DEFAULT_IS_QUIET_TIME_ENABLED,
            ),
            quietTimeStarts = storage.getStringOrDefault(
                key = NotificationSettingKey.QuietTimeStarts.value,
                defValue = NOTIFICATION_PREFERENCE_DEFAULT_QUIET_TIME_STARTS,
            ),
            quietTimeEnds = storage.getStringOrDefault(
                key = NotificationSettingKey.QuietTimeEnds.value,
                defValue = NOTIFICATION_PREFERENCE_DEFAULT_QUIET_TIME_END,
            ),
            isNotificationDuringQuietTimeEnabled = storage.getBoolean(
                key = NotificationSettingKey.NotificationDuringQuietTimeEnabled.value,
                defValue = NOTIFICATION_PREFERENCE_DEFAULT_IS_NOTIFICATION_DURING_QUIET_TIME_ENABLED,
            ),
            messageActionsOrder = NotificationActionTokens.parseOrder(
                storage.getStringOrDefault(
                    key = NotificationSettingKey.MessageActionsOrder.value,
                    defValue = NotificationActionTokens.serializeOrder(
                        NOTIFICATION_PREFERENCE_DEFAULT_MESSAGE_ACTIONS_ORDER,
                    ),
                ),
            ),
            messageActionsCutoff = storage.getInt(
                key = NotificationSettingKey.MessageActionsCutoff.value,
                defValue = NOTIFICATION_PREFERENCE_DEFAULT_MESSAGE_ACTIONS_CUTOFF,
            ),
            isSummaryDeleteActionEnabled = storage.getBoolean(
                key = NotificationSettingKey.IsSummaryDeleteActionEnabled.value,
                defValue = NOTIFICATION_PREFERENCE_DEFAULT_IS_SUMMARY_DELETE_ACTION_ENABLED,
            ),
            isShowContactPictureInNotification = storage.getBoolean(
                key = NotificationSettingKey.ShowContactPictureInNotification.value,
                defValue = NOTIFICATION_PREFERENCE_DEFAULT_IS_SHOW_CONTACT_PICTURE_IN_NOTIFICATION,
            ),
            notificationQuickDeleteBehaviour = notificationQuickDeleteBehaviour,
            lockScreenNotificationVisibility = storage.getEnumOrDefault(
                key = NotificationSettingKey.LockScreenNotificationVisibility.value,
                default = NOTIFICATION_PREFERENCE_DEFAULT_LOCK_SCREEN_NOTIFICATION_VISIBILITY,
            ),
        ).let { FixedSettingsPolicy.normalize(it) }
    }

    override fun getConfig(): NotificationPreference = configState.value
    override fun getConfigFlow(): Flow<NotificationPreference> = configState

    override fun save(config: NotificationPreference) = port.save(config)
    override fun saveChanges(previous: NotificationPreference, next: NotificationPreference) = port.saveChanges(previous, next)

    private fun normalize(value: NotificationPreference): NotificationPreference = FixedSettingsPolicy.normalize(value)

    private fun encode(storageEditor: StorageEditor, config: NotificationPreference) {
        storageEditor.putString(NotificationSettingKey.QuietTimeEnds.value, config.quietTimeEnds)
        storageEditor.putString(NotificationSettingKey.QuietTimeStarts.value, config.quietTimeStarts)
        storageEditor.putBoolean(
            NotificationSettingKey.QuietTimeEnabled.value,
            config.isQuietTimeEnabled,
        )
        storageEditor.putBoolean(
            NotificationSettingKey.NotificationDuringQuietTimeEnabled.value,
            config.isNotificationDuringQuietTimeEnabled,
        )
        storageEditor.putString(
            NotificationSettingKey.MessageActionsOrder.value,
            NotificationActionTokens.serializeOrder(config.messageActionsOrder),
        )
        storageEditor.putInt(NotificationSettingKey.MessageActionsCutoff.value, config.messageActionsCutoff)
        storageEditor.putBoolean(
            NotificationSettingKey.IsSummaryDeleteActionEnabled.value,
            config.isSummaryDeleteActionEnabled,
        )
        storageEditor.putBoolean(
            NotificationSettingKey.ShowContactPictureInNotification.value,
            config.isShowContactPictureInNotification,
        )
        storageEditor.putEnum(
            NotificationSettingKey.NotificationQuickDeleteBehaviour.value,
            config.notificationQuickDeleteBehaviour,
        )
        storageEditor.putEnum(
            NotificationSettingKey.LockScreenNotificationVisibility.value,
            config.lockScreenNotificationVisibility,
        )
    }

    override fun receive(scope: PreferenceScope) = port.receive(scope)
}

enum class NotificationSettingKey(val value: String) {

    QuietTimeEnds("quietTimeEnds"),
    QuietTimeStarts("quietTimeStarts"),
    QuietTimeEnabled("quietTimeEnabled"),
    NotificationDuringQuietTimeEnabled("notificationDuringQuietTimeEnabled"),
    MessageActionsOrder("messageActionsOrder"),
    MessageActionsCutoff("messageActionsCutoff"),
    IsSummaryDeleteActionEnabled("isSummaryDeleteActionEnabled"),
    NotificationQuickDeleteBehaviour("notificationQuickDelete"),
    LockScreenNotificationVisibility("lockScreenNotificationVisibility"),
    ShowContactPictureInNotification("showContactPictureInNotification"),
}
interface NotificationPreferenceManager : PreferenceManager<NotificationPreference>
