package app.smallthings.email.core.preference.display.visualSettings.message.list

import app.smallthings.email.core.preference.FixedSettingsPolicy

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.preference.PreferenceChangeBroker
import app.smallthings.email.core.preference.PreferenceChangeSubscriber
import app.smallthings.email.core.preference.PreferenceScope
import app.smallthings.email.core.preference.OrderedPreferenceWrites
import app.smallthings.email.core.preference.storage.Storage
import app.smallthings.email.core.preference.storage.StorageProvider
import app.smallthings.email.core.preference.storage.getEnumOrDefault
import app.smallthings.email.core.preference.storage.putEnum

private const val TAG = "DefaultMessageListPreferencesManager"

class DefaultMessageListPreferencesManager(
    private val logger: Logger,
    private val storageProvider: StorageProvider,
    preferenceChangeBroker: PreferenceChangeBroker,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    scope: CoroutineScope = CoroutineScope(SupervisorJob()),
) : MessageListPreferencesManager, PreferenceChangeSubscriber {

    init {
        preferenceChangeBroker.subscribe(this)
    }
    private val preferences = MutableStateFlow(value = loadPreferences())
    private val admissionLock = Any()
    private val writes = OrderedPreferenceWrites(scope, ioDispatcher)

    private val storage: Storage
        get() = storageProvider.storage

    override fun save(config: DisplayMessageListSettings) = synchronized(admissionLock) {
        val effective = FixedSettingsPolicy.normalize(config)
        preferences.update { effective }
        writes.enqueue { write(effective) }
    }

    private fun loadPreferences(): DisplayMessageListSettings = DisplayMessageListSettings(
        isColorizeMissingContactPictures = storage.getBoolean(
            DisplayMessageListSettingKey.ColorizeMissingContactPicture.value,
            MESSAGE_LIST_SETTINGS_DEFAULT_IS_COLORIZE_MISSING_CONTACT_PICTURE,
        ),
        isChangeContactNameColor = storage.getBoolean(
            DisplayMessageListSettingKey.ChangeRegisteredNameColor.value,
            MESSAGE_LIST_SETTINGS_DEFAULT_IS_CHANGE_CONTACT_NAME_COLOR,
        ),
        isUseBackgroundAsUnreadIndicator = storage.getBoolean(
            DisplayMessageListSettingKey.UseBackgroundAsUnreadIndicator.value,
            MESSAGE_LIST_SETTINGS_DEFAULT_IS_USE_BACKGROUND_AS_INDICATOR,
        ),
        isShowCorrespondentNames = storage.getBoolean(
            DisplayMessageListSettingKey.ShowCorrespondentNames.value,
            MESSAGE_LIST_SETTINGS_DEFAULT_IS_SHOW_CORRESPONDENT_NAMES,
        ),
        isShowContactName = storage.getBoolean(
            DisplayMessageListSettingKey.ShowContactName.value,
            MESSAGE_LIST_SETTINGS_DEFAULT_IS_SHOW_CONTACT_NAME,
        ),
        isShowContactPicture = storage.getBoolean(
            DisplayMessageListSettingKey.ShowContactPicture.value,
            MESSAGE_LIST_SETTINGS_DEFAULT_IS_SHOW_CONTACT_PICTURE,
        ),
        previewLines = storage.getInt(
            DisplayMessageListSettingKey.MessageListPreviewLines.value,
            MESSAGE_LIST_SETTINGS_DEFAULT_PREVIEW_LINES,
        ),
        uiDensity = storage.getEnumOrDefault(
            DisplayMessageListSettingKey.MessageListDensity.value,
            MESSAGE_LIST_SETTINGS_DEFAULT_UI_DENSITY,
        ),
        contactNameColor = storage.getInt(
            DisplayMessageListSettingKey.RegisteredNameColor.value,
            DISPLAY_SETTINGS_DEFAULT_CONTACT_NAME_COLOR,
        ),
        dateTimeFormat = storage.getEnumOrDefault(
            DisplayMessageListSettingKey.MessageListDateTimeFormat.value,
            MESSAGE_LIST_SETTINGS_DEFAULT_DATE_TIME_FORMAT,
        ),
    ).let { FixedSettingsPolicy.normalize(it) }

    private fun write(preferences: DisplayMessageListSettings) {
        val storageEditor = storageProvider.createStorageEditor()
        storageEditor.putBoolean(
            DisplayMessageListSettingKey.ChangeRegisteredNameColor.value,
            preferences.isChangeContactNameColor,
        )
        storageEditor.putBoolean(
            DisplayMessageListSettingKey.ColorizeMissingContactPicture.value,
            preferences.isColorizeMissingContactPictures,
        )
        storageEditor.putBoolean(
            DisplayMessageListSettingKey.ShowContactPicture.value,
            preferences.isShowContactPicture,
        )
        storageEditor.putBoolean(
            DisplayMessageListSettingKey.UseBackgroundAsUnreadIndicator.value,
            preferences.isUseBackgroundAsUnreadIndicator,
        )
        storageEditor.putBoolean(DisplayMessageListSettingKey.ShowContactName.value, preferences.isShowContactName)
        storageEditor.putBoolean(
            DisplayMessageListSettingKey.ShowCorrespondentNames.value,
            preferences.isShowCorrespondentNames,
        )
        storageEditor.putInt(DisplayMessageListSettingKey.MessageListPreviewLines.value, preferences.previewLines)
        storageEditor.putInt(DisplayMessageListSettingKey.RegisteredNameColor.value, preferences.contactNameColor)
        storageEditor.putEnum(DisplayMessageListSettingKey.MessageListDensity.value, preferences.uiDensity)
        storageEditor.putEnum(DisplayMessageListSettingKey.MessageListDateTimeFormat.value, preferences.dateTimeFormat)
        storageEditor.commit().also { commited ->
            logger.verbose(TAG) { "writeConfig: storageEditor.commit() resulted in: $commited" }
        }
    }

    override fun getConfig(): DisplayMessageListSettings = preferences.value
    override fun getConfigFlow(): Flow<DisplayMessageListSettings> = preferences

    override fun receive(scope: PreferenceScope) {
        synchronized(admissionLock) {
            // The admitted value is newer than a reload from storage while its write is pending.
            if (writes.hasPendingWrites) return
            if (scope == PreferenceScope.ALL || scope == PreferenceScope.DISPLAY_VISUAL_MESSAGE_LIST) {
                preferences.update { loadPreferences() }
            }
        }
    }
}
