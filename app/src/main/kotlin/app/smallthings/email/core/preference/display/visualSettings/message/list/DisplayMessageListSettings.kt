package app.smallthings.email.core.preference.display.visualSettings.message.list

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

const val MESSAGE_LIST_SETTINGS_DEFAULT_IS_SHOW_CORRESPONDENT_NAMES = true
const val MESSAGE_LIST_SETTINGS_DEFAULT_IS_SHOW_CONTACT_NAME = false
const val MESSAGE_LIST_SETTINGS_DEFAULT_IS_SHOW_CONTACT_PICTURE = true
const val MESSAGE_LIST_SETTINGS_DEFAULT_IS_CHANGE_CONTACT_NAME_COLOR = true
const val MESSAGE_LIST_SETTINGS_DEFAULT_PREVIEW_LINES = 2
val MESSAGE_LIST_SETTINGS_DEFAULT_DATE_TIME_FORMAT = MessageListDateTimeFormat.Contextual

data class DisplayMessageListSettings(
    val isShowCorrespondentNames: Boolean = MESSAGE_LIST_SETTINGS_DEFAULT_IS_SHOW_CORRESPONDENT_NAMES,
    val isShowContactName: Boolean = MESSAGE_LIST_SETTINGS_DEFAULT_IS_SHOW_CONTACT_NAME,
    val isShowContactPicture: Boolean = MESSAGE_LIST_SETTINGS_DEFAULT_IS_SHOW_CONTACT_PICTURE,
    val previewLines: Int = MESSAGE_LIST_SETTINGS_DEFAULT_PREVIEW_LINES,
    val dateTimeFormat: MessageListDateTimeFormat = MESSAGE_LIST_SETTINGS_DEFAULT_DATE_TIME_FORMAT,
)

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

enum class MessageListDateTimeFormat {

    /**
     * The default setting with the following rules:
     *  - For messages received today: show only the time (localized)
     *      - Examples: 2:34PM or 14:34
     *  - For Yesterday: display "Yesterday" in localized text
     *  - Between 1 and 7 days ago, exclusive (not including yesterday or the current day): display Day of Week
     *      - Example: "Wednesday"
     *  - >= 7 days prior: display Month and Day for date: March 15th
     *  - >= 1 year prior: Full date with locale respected
     *      - Examples: "1/23/2026 1:23PM" "23/1/2026 13:23"
     */
    Contextual,

    /**
     * Full date and time for every item on the list
     *  - This matches the format of the 1 year prior in the contextual setting
     *      - Examples: "1/23/2026 1:23PM" "23/1/2026 13:23"
     */
    Full,

    /**
     * ISO 8601 - like format
     *  - Examples: "2026-01-23 13:23"
     */
    ISO,
}

enum class DisplayMessageListSettingKey(val value: String) {

    ColorizeMissingContactPicture("colorizeMissingContactPictures"),
    ChangeRegisteredNameColor("changeRegisteredNameColor"),
    UseBackgroundAsUnreadIndicator("isUseBackgroundAsUnreadIndicator"),
    ShowCorrespondentNames("showCorrespondentNames"),
    ShowContactName("showContactName"),
    ShowContactPicture("showContactPicture"),
    MessageListPreviewLines("messageListPreviewLines"),
    MessageListDensity("messageListDensity"),
    RegisteredNameColor("registeredNameColor"),
    MessageListDateTimeFormat("messageListDateTimeFormat"),
}

interface MessageListPreferencesManager : PreferenceManager<DisplayMessageListSettings>

/** Legacy message-list density backup values introduced in settings version 86. */
enum class UiDensity {
    Compact,
    Default,
    Relaxed,
}
