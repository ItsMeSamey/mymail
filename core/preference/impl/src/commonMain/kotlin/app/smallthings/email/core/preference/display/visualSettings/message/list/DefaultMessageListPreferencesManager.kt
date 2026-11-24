package app.smallthings.email.core.preference.display.visualSettings.message.list

import app.smallthings.email.core.preference.FixedSettingsPolicy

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
import app.smallthings.email.core.preference.storage.getEnumOrDefault
import app.smallthings.email.core.preference.storage.putEnum

class DefaultMessageListPreferencesManager(
    logger: Logger,
    storageProvider: StorageProvider,
    preferenceChangeBroker: PreferenceChangeBroker,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    private val writes: PendingPreferenceWrites = PendingPreferenceWrites(storageProvider, logger),
) : MessageListPreferencesManager, PreferenceChangeSubscriber {

    private val preferences = MutableStateFlow(value = loadPreferences())
    private val policyKeys = FixedSettingsPolicy.storageValues(isDebugBuild = false).keys
    private val admissionLock = Any()

    init {
        preferenceChangeBroker.subscribe(this)
    }


    override fun save(config: DisplayMessageListSettings) = synchronized(admissionLock) {
        admit(loadPreferences(), config)
    }

    override fun saveChanges(previous: DisplayMessageListSettings, next: DisplayMessageListSettings) =
        synchronized(admissionLock) { admit(previous, next) }

    private fun admit(previous: DisplayMessageListSettings, next: DisplayMessageListSettings) {
        writes.admit(normalize(previous), normalize(next), ::encode, policyKeys)
        preferences.value = loadPreferences()
        writes.scheduleFlush(scope, ioDispatcher)
    }

    private fun normalize(value: DisplayMessageListSettings): DisplayMessageListSettings = FixedSettingsPolicy.normalize(value)

    private fun encode(storageEditor: StorageEditor, config: DisplayMessageListSettings) {
        storageEditor.putBoolean(
            DisplayMessageListSettingKey.ChangeRegisteredNameColor.value,
            config.isChangeContactNameColor,
        )
        storageEditor.putBoolean(
            DisplayMessageListSettingKey.ColorizeMissingContactPicture.value,
            config.isColorizeMissingContactPictures,
        )
        storageEditor.putBoolean(
            DisplayMessageListSettingKey.ShowContactPicture.value,
            config.isShowContactPicture,
        )
        storageEditor.putBoolean(
            DisplayMessageListSettingKey.UseBackgroundAsUnreadIndicator.value,
            config.isUseBackgroundAsUnreadIndicator,
        )
        storageEditor.putBoolean(DisplayMessageListSettingKey.ShowContactName.value, config.isShowContactName)
        storageEditor.putBoolean(
            DisplayMessageListSettingKey.ShowCorrespondentNames.value,
            config.isShowCorrespondentNames,
        )
        storageEditor.putInt(DisplayMessageListSettingKey.MessageListPreviewLines.value, config.previewLines)
        storageEditor.putInt(DisplayMessageListSettingKey.RegisteredNameColor.value, config.contactNameColor)
        storageEditor.putEnum(DisplayMessageListSettingKey.MessageListDensity.value, config.uiDensity)
        storageEditor.putEnum(DisplayMessageListSettingKey.MessageListDateTimeFormat.value, config.dateTimeFormat)
    }

    private fun loadPreferences(storage: Storage = writes.snapshot()): DisplayMessageListSettings = DisplayMessageListSettings(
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

    override fun getConfig(): DisplayMessageListSettings = preferences.value
    override fun getConfigFlow(): Flow<DisplayMessageListSettings> = preferences

    override fun receive(scope: PreferenceScope) {
        if (scope != PreferenceScope.ALL && scope != PreferenceScope.DISPLAY_VISUAL_MESSAGE_LIST) return
        writes.refreshCommitted()
        synchronized(admissionLock) {
            preferences.value = loadPreferences()
        }
    }
}
