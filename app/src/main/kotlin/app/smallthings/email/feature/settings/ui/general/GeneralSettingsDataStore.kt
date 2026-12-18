package app.smallthings.email.legacy.ui.settings.general

import androidx.preference.PreferenceDataStore
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.core.preference.Control
import app.smallthings.email.core.preference.LiveSettings
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.display.visualSettings.message.list.DisplayMessageListSettings
import app.smallthings.email.core.common.action.SwipePolicy
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListDateTimeFormat
import app.smallthings.email.core.preference.interaction.InteractionSettings
import app.smallthings.email.core.preference.interaction.InteractionSettingKey
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.interaction.PostMarkAsUnreadNavigation
import app.smallthings.email.core.preference.network.NETWORK_SETTINGS_REMOTE_IMAGE_CACHE_SIZES_MIB
import app.smallthings.email.core.preference.network.StorageLimitKey
import app.smallthings.email.core.preference.network.StorageLimits

class GeneralSettingsDataStore(
    private val generalSettingsManager: GeneralSettingsManager,
    private val displayCoreSettings: DisplayCoreSettingsPreferenceManager,
    private val interactionOwner: InteractionSettingsPreferenceManager,
) : PreferenceDataStore() {

    private var skipSaveSettings = false

    override fun getBoolean(key: String, defValue: Boolean): Boolean {
        val config = generalSettingsManager.getConfig()
        val display = config.display
        val list = display.visualSettings.messageListSettings
        return when (LiveSettings.toggle(key)) {
            Control.Correspondents -> list.isShowCorrespondentNames
            Control.SenderFirst -> display.inboxSettings.isMessageListSenderAboveSubject
            Control.ContactName -> list.isShowContactName
            Control.ContactPicture -> list.isShowContactPicture
            Control.Threaded -> display.inboxSettings.isThreadedViewEnabled
            Control.AutoFit -> display.visualSettings.isAutoFitWidth
            Control.Incognito -> config.privacy.isIncognitoKeyboardEnabled
            Control.Debug -> config.debugging.isDebugLoggingEnabled
            Control.SyncDebug -> config.debugging.isSyncLoggingEnabled
            else -> defValue
        }
    }

    override fun putBoolean(key: String, value: Boolean) {
        val field = LiveSettings.toggle(key) ?: return
        managed { current ->
            val display = current.display
            val inbox = display.inboxSettings
            when (field) {
                Control.Correspondents -> current.list { copy(isShowCorrespondentNames = value) }
                Control.ContactName -> current.list { copy(isShowContactName = value) }
                Control.ContactPicture -> current.list { copy(isShowContactPicture = value) }
                Control.SenderFirst -> current.copy(display = display.copy(
                    inboxSettings = inbox.copy(isMessageListSenderAboveSubject = value),
                ))
                Control.Threaded -> current.copy(display = display.copy(
                    inboxSettings = inbox.copy(isThreadedViewEnabled = value),
                ))
                Control.AutoFit -> current.copy(display = display.copy(
                    visualSettings = display.visualSettings.copy(isAutoFitWidth = value),
                ))
                Control.Incognito -> current.copy(privacy = current.privacy.copy(isIncognitoKeyboardEnabled = value))
                Control.Debug -> current.copy(debugging = current.debugging.copy(isDebugLoggingEnabled = value))
                Control.SyncDebug -> current.copy(debugging = current.debugging.copy(isSyncLoggingEnabled = value))
                else -> error("Unknown toggle binding")
            }
        }
    }

    private inline fun GeneralSettings.list(edit: DisplayMessageListSettings.() -> DisplayMessageListSettings): GeneralSettings {
        val visual = display.visualSettings
        return copy(display = display.copy(visualSettings = visual.copy(messageListSettings = visual.messageListSettings.edit())))
    }

    override fun getInt(key: String?, defValue: Int): Int =
        if (key == LiveSettings.zoomKey) LegacyMail.fontSizes.messageViewContentAsPercent else defValue

    override fun putInt(key: String?, value: Int) {
        if (key != LiveSettings.zoomKey) return
        LegacyMail.fontSizes.messageViewContentAsPercent = value
        saveSettings()
    }

    override fun getString(key: String, defValue: String?): String? {
        val field = LiveSettings[key]
        if (field == Control.Theme) return LiveSettings.themes[displayCoreSettings.getConfig().appTheme.ordinal]
        val config = generalSettingsManager.getConfig()
        StorageLimitKey.fromKey(key)?.let { return config.network.storageLimits.value(it).toString() }
        LiveSettings.font(key)?.let { return LegacyMail.fontSizes[it].toString() }
        val list = config.display.visualSettings.messageListSettings
        return when (field) {
            Control.RemoteImages -> config.network.remoteImageCacheSizeMiB.toString()
            Control.PreviewLines -> list.previewLines.toString()
            Control.DateFormat -> list.dateTimeFormat.toString()
            else -> config.interaction.choiceValue(field) ?: defValue
        }
    }

    override fun putString(key: String, value: String?) {
        if (value == null) return
        StorageLimitKey.fromKey(key)?.let { limitKey ->
            val mib = value.toIntOrNull()?.takeIf { it in StorageLimits.CHOICES_MIB } ?: return
            generalSettingsManager.update { current ->
                val updated = current.network.storageLimits.withValue(limitKey, mib)
                current.copy(network = current.network.copy(storageLimits = updated))
            }
            return
        }
        LiveSettings.font(key)?.let {
            LegacyMail.fontSizes[it] = value.toInt()
            saveSettings()
            return
        }
        when (val field = LiveSettings[key]) {
            Control.Theme -> {
                val mode = AppTheme.entries.getOrNull(LiveSettings.themes.indexOf(value)) ?: throw AssertionError()
                val current = displayCoreSettings.getConfig()
                if (current.appTheme != mode) displayCoreSettings.save(current.copy(appTheme = mode))
            }
            Control.RemoteImages -> {
                val limit = value.toIntOrNull()?.takeIf { it in NETWORK_SETTINGS_REMOTE_IMAGE_CACHE_SIZES_MIB } ?: return
                generalSettingsManager.update { current ->
                    current.copy(network = current.network.copy(remoteImageCacheSizeMiB = limit))
                }
            }
            Control.PreviewLines -> {
                val lines = value.toInt()
                managed { it.list { copy(previewLines = lines) } }
            }
            Control.DateFormat -> managed { it.list { copy(dateTimeFormat = MessageListDateTimeFormat.valueOf(value)) } }
            Control.SwipeRight, Control.SwipeLeft, Control.AfterRemoval, Control.AfterUnread ->
                generalSettingsManager.update { it.copy(interaction = it.interaction.withChoice(field, value)) }
            else -> return
        }
    }

    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? {
        if (LiveSettings[key] != Control.Confirmations) return defValues
        val names = LiveSettings.confirmation
        return mutableSetOf<String>().apply {
            val value = generalSettingsManager.getConfig().interaction
            if (value.isConfirmDelete) add(names[0])
            if (value.isConfirmDeleteStarred) add(names[1])
            if (value.isConfirmDeleteFromNotification) add(names[2])
            if (value.isConfirmSpam) add(names[3])
            if (value.isConfirmDiscardMessage) add(names[4])
            if (value.isConfirmMarkAllRead) add(names[5])
        }
    }

    override fun putStringSet(key: String, values: MutableSet<String>?) {
        if (LiveSettings[key] != Control.Confirmations) return
        val checked = values ?: emptySet<String>()
        val names = LiveSettings.confirmation
        managed { current ->
            current.copy(interaction = current.interaction.copy(
                isConfirmDelete = names[0] in checked,
                isConfirmDeleteStarred = names[1] in checked,
                isConfirmDeleteFromNotification = names[2] in checked,
                isConfirmSpam = names[3] in checked,
                isConfirmDiscardMessage = names[4] in checked,
                isConfirmMarkAllRead = names[5] in checked,
            ))
        }
    }

    // Keep the legacy suppression lifetime across reentrant or failed owner updates.
    private fun managed(update: (GeneralSettings) -> GeneralSettings) {
        skipSaveSettings = true
        generalSettingsManager.update(update)
        saveSettings()
    }

    private fun saveSettings() {
        if (skipSaveSettings) skipSaveSettings = false else LegacyMail.saveSettingsAsync()
    }

    /** Admission and the expected choice comparison stay under the current journal snapshot. */
    internal fun commitInteractionChoice(key: String, expected: String, value: String) {
        val field = LiveSettings[key]
        val storageKey = when (field) {
            Control.SwipeRight -> InteractionSettingKey.SwipeActionRight
            Control.SwipeLeft -> InteractionSettingKey.SwipeActionLeft
            Control.AfterRemoval -> InteractionSettingKey.MessageViewPostDeleteAction
            Control.AfterUnread -> InteractionSettingKey.MessageViewPostMarkAsRead
            else -> error("Unknown interaction choice: $key")
        }
        interactionOwner.updateChoice(storageKey) { current ->
            if (current.choiceValue(field) == expected) current.withChoice(field, value) else current
        }
    }

    private fun InteractionSettings.withChoice(field: Control?, value: String): InteractionSettings = when (field) {
        Control.SwipeRight -> copy(swipeActions = swipeActions.copy(rightAction = SwipePolicy.parse(value)))
        Control.SwipeLeft -> copy(swipeActions = swipeActions.copy(leftAction = SwipePolicy.parse(value)))
        Control.AfterRemoval -> copy(messageViewPostRemoveNavigation = value)
        Control.AfterUnread -> copy(messageViewPostMarkAsUnreadNavigation = PostMarkAsUnreadNavigation.valueOf(value))
        else -> error("Unknown interaction choice")
    }

    private fun InteractionSettings.choiceValue(field: Control?): String? = when (field) {
        Control.SwipeRight -> SwipePolicy.selected(swipeActions.rightAction)
        Control.SwipeLeft -> SwipePolicy.selected(swipeActions.leftAction)
        Control.AfterRemoval -> messageViewPostRemoveNavigation
        Control.AfterUnread -> messageViewPostMarkAsUnreadNavigation.name
        else -> null
    }
}
