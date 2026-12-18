package app.smallthings.email.core.preference.display.visualSettings.message.list

import app.smallthings.email.core.preference.FixedSettingsPolicy

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.preference.PreferencePort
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
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    private val writes: PendingPreferenceWrites = PendingPreferenceWrites(storageProvider, logger),
) : MessageListPreferencesManager, PreferenceChangeSubscriber {

    private val preferences = MutableStateFlow(value = loadPreferences())
    private val policyKeys = FixedSettingsPolicy.storageValues(isDebugBuild = false).keys

    private val port = PreferencePort(
        PreferenceScope.DISPLAY_VISUAL_MESSAGE_LIST, writes, scope, ioDispatcher,
        preferences, ::loadPreferences, ::encode, policyKeys,
    )

    init { preferenceChangeBroker.subscribe(this) }

    override fun save(config: DisplayMessageListSettings) = port.save(config)
    override fun saveChanges(previous: DisplayMessageListSettings, next: DisplayMessageListSettings) = port.saveChanges(previous, next)

    private fun encode(storageEditor: StorageEditor, config: DisplayMessageListSettings) {
        FixedSettingsPolicy.record(storageEditor, DisplayMessageListSettingKey.ChangeRegisteredNameColor.value)
        FixedSettingsPolicy.record(storageEditor, DisplayMessageListSettingKey.ColorizeMissingContactPicture.value)
        storageEditor.putBoolean(
            DisplayMessageListSettingKey.ShowContactPicture.value,
            config.isShowContactPicture,
        )
        FixedSettingsPolicy.record(storageEditor, DisplayMessageListSettingKey.UseBackgroundAsUnreadIndicator.value)
        storageEditor.putBoolean(DisplayMessageListSettingKey.ShowContactName.value, config.isShowContactName)
        storageEditor.putBoolean(
            DisplayMessageListSettingKey.ShowCorrespondentNames.value,
            config.isShowCorrespondentNames,
        )
        storageEditor.putInt(DisplayMessageListSettingKey.MessageListPreviewLines.value, config.previewLines)
        FixedSettingsPolicy.record(storageEditor, DisplayMessageListSettingKey.MessageListDensity.value)
        storageEditor.putEnum(DisplayMessageListSettingKey.MessageListDateTimeFormat.value, config.dateTimeFormat)
    }

    private fun loadPreferences(storage: Storage = writes.snapshot()): DisplayMessageListSettings = DisplayMessageListSettings(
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
        dateTimeFormat = storage.getEnumOrDefault(
            DisplayMessageListSettingKey.MessageListDateTimeFormat.value,
            MESSAGE_LIST_SETTINGS_DEFAULT_DATE_TIME_FORMAT,
        ),
    )

    override fun getConfig(): DisplayMessageListSettings = preferences.value
    override fun getConfigFlow(): Flow<DisplayMessageListSettings> = preferences

    override fun receive(scope: PreferenceScope) = port.receive(scope)
}
