package app.smallthings.email.core.preference.notification

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.common.notification.NotificationActionTokens
import app.smallthings.email.core.preference.FixedSettingsPolicy
import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangeSubscriber
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.OrderedPreferenceWrites
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.core.preference.storage.getEnumOrDefault
import app.smallthings.email.core.preference.storage.putEnum

private const val TAG = "DefaultNotificationPreferenceManager"

class DefaultNotificationPreferenceManager(
    private val logger: Logger,
    private val storageProvider: StorageProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private var scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    preferenceChangeBroker: PreferenceChangeBroker,
) : NotificationPreferenceManager, PreferenceChangeSubscriber {

    init {
        preferenceChangeBroker.subscribe(this)
    }
    private val admissionLock = Any()
    private val writes = OrderedPreferenceWrites(scope, ioDispatcher)
    private val storage: Storage
        get() = storageProvider.storage

    private val initialConfig: NotificationPreference
        get() = getConfigFromStorage(storage)
    private val configState = MutableStateFlow(
        value = initialConfig,
    )

    private fun getConfigFromStorage(storage: Storage): NotificationPreference {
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

    override fun save(config: NotificationPreference) = synchronized(admissionLock) {
        val effective = FixedSettingsPolicy.normalize(config)
        logger.debug(TAG) { "writeConfig() called with: config = $effective" }
        configState.update { effective }
        writes.enqueue {
            val storageEditor = storageProvider.createStorageEditor()
            storageEditor.putString(NotificationSettingKey.QuietTimeEnds.value, effective.quietTimeEnds)
            storageEditor.putString(NotificationSettingKey.QuietTimeStarts.value, effective.quietTimeStarts)
            storageEditor.putBoolean(
                NotificationSettingKey.QuietTimeEnabled.value,
                effective.isQuietTimeEnabled,
            )
            storageEditor.putBoolean(
                NotificationSettingKey.NotificationDuringQuietTimeEnabled.value,
                effective.isNotificationDuringQuietTimeEnabled,
            )
            storageEditor.putString(
                NotificationSettingKey.MessageActionsOrder.value,
                NotificationActionTokens.serializeOrder(effective.messageActionsOrder),
            )
            storageEditor.putInt(NotificationSettingKey.MessageActionsCutoff.value, effective.messageActionsCutoff)
            storageEditor.putBoolean(
                NotificationSettingKey.IsSummaryDeleteActionEnabled.value,
                effective.isSummaryDeleteActionEnabled,
            )
            storageEditor.putBoolean(
                NotificationSettingKey.ShowContactPictureInNotification.value,
                effective.isShowContactPictureInNotification,
            )
            storageEditor.putEnum(
                NotificationSettingKey.NotificationQuickDeleteBehaviour.value,
                effective.notificationQuickDeleteBehaviour,
            )
            storageEditor.putEnum(
                NotificationSettingKey.LockScreenNotificationVisibility.value,
                effective.lockScreenNotificationVisibility,
            )
            storageEditor.commit().also { commited ->
                logger.verbose(TAG) { "writeConfig: storageEditor.commit() resulted in: $commited" }
            }
        }
    }

    override fun receive(scope: PreferenceScope) {
        synchronized(admissionLock) {
            // The admitted value is newer than a reload from storage while its write is pending.
            if (writes.hasPendingWrites) return
            if (scope == PreferenceScope.ALL || scope == PreferenceScope.NOTIFICATION) {
                configState.update { getConfigFromStorage(storage) }
            }
        }
    }
}
