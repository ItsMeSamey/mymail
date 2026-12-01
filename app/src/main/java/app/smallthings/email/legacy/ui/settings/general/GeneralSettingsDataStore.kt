package app.smallthings.email.legacy.ui.settings.general

import androidx.preference.PreferenceDataStore
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.ui.base.AppLanguageManager
import app.smallthings.email.core.common.action.SwipeAction
import app.smallthings.email.core.preference.AppTheme
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.SplitViewMode
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListDateTimeFormat
import app.smallthings.email.core.preference.interaction.InteractionSettings
import app.smallthings.email.core.preference.interaction.InteractionSettingKey
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.core.preference.interaction.PostMarkAsUnreadNavigation
import app.smallthings.email.core.preference.network.NETWORK_SETTINGS_REMOTE_IMAGE_CACHE_SIZES_MIB
import app.smallthings.email.core.preference.network.StorageLimitKey
import app.smallthings.email.core.preference.network.StorageLimits
import app.smallthings.email.core.preference.network.NetworkSettingKey

@Suppress("LargeClass")
class GeneralSettingsDataStore(
    private val appLanguageManager: AppLanguageManager,
    private val generalSettingsManager: GeneralSettingsManager,
    private val displayCoreSettings: DisplayCoreSettingsPreferenceManager,
    private val interactionOwner: InteractionSettingsPreferenceManager,
) : PreferenceDataStore() {

    private var skipSaveSettings = false

    @Suppress("CyclomaticComplexMethod")
    override fun getBoolean(key: String, defValue: Boolean): Boolean {
        val config = generalSettingsManager.getConfig()
        val debuggingSettings = config.debugging
        val inboxSettings = config.display.inboxSettings
        val privacySettings = config.privacy
        val visualSettings = config.display.visualSettings
        val messageListSettings = visualSettings.messageListSettings
        return when (key) {
            "show_unified_inbox" -> inboxSettings.isShowUnifiedInbox
            "messagelist_show_correspondent_names" -> messageListSettings.isShowCorrespondentNames
            "messagelist_sender_above_subject" -> inboxSettings.isMessageListSenderAboveSubject
            "messagelist_show_contact_name" -> messageListSettings.isShowContactName
            "messagelist_show_contact_picture" -> messageListSettings.isShowContactPicture
            "messagelist_colorize_missing_contact_pictures" -> messageListSettings.isColorizeMissingContactPictures
            "messagelist_background_as_unread_indicator" -> messageListSettings.isUseBackgroundAsUnreadIndicator
            "threaded_view" -> inboxSettings.isThreadedViewEnabled
            "messageview_autofit_width" -> visualSettings.isAutoFitWidth
            "drawerExpandAllFolder" -> visualSettings.drawerExpandAllFolder
            "privacy_incognito_keyboard" -> privacySettings.isIncognitoKeyboardEnabled
            "debug_logging" -> debuggingSettings.isDebugLoggingEnabled
            "sync_debug_logging" -> debuggingSettings.isSyncLoggingEnabled
            else -> defValue
        }
    }

    override fun putBoolean(key: String, value: Boolean) {
        when (key) {
            "drawerExpandAllFolder" -> setDrawerExpandAllFolder(drawerExpandAllFolder = value)
            "show_unified_inbox" -> setIsShowUnifiedInbox(value)
            "messagelist_show_correspondent_names" -> setIsShowCorrespondentNames(isShowCorrespondentNames = value)
            "messagelist_sender_above_subject" -> setIsMessageListSenderAboveSubject(
                isMessageListSenderAboveSubject = value,
            )

            "messagelist_show_contact_name" -> setIsShowContactName(isShowContactName = value)
            "messagelist_show_contact_picture" -> setIsShowContactPicture(isShowContactPicture = value)
            "messagelist_colorize_missing_contact_pictures" -> setIsColorizeMissingContactPictures(
                isColorizeMissingContactPictures = value,
            )

            "messagelist_background_as_unread_indicator" -> setIsUseBackgroundAsUnreadIndicator(
                isUseBackgroundAsUnreadIndicator = value,
            )

            "threaded_view" -> setIsThreadedViewEnabled(isThreadedViewEnabled = value)
            "messageview_autofit_width" -> setIsAutoFitWidth(isAutoFitWidth = value)

            "privacy_incognito_keyboard" -> setIsIncognitoKeyboardEnabled(isIncognitoKeyboardEnabled = value)
            "debug_logging" -> setIsDebugLoggingEnabled(isDebugLoggingEnabled = value)
            "sync_debug_logging" -> setIsSyncLoggingEnabled(isSyncLoggingEnabled = value)
            else -> return
        }

        saveSettings()
    }

    override fun getInt(key: String?, defValue: Int): Int {
        return when (key) {
            "message_view_content_font_slider" -> LegacyMail.fontSizes.messageViewContentAsPercent
            else -> defValue
        }
    }

    override fun putInt(key: String?, value: Int) {
        when (key) {
            "message_view_content_font_slider" -> LegacyMail.fontSizes.messageViewContentAsPercent = value
            else -> return
        }

        saveSettings()
    }

    override fun getString(key: String, defValue: String?): String? {
        if (key == "theme") return appThemeToString(displayCoreSettings.getConfig().appTheme)
        val config = generalSettingsManager.getConfig()
        StorageLimitKey.fromKey(key)?.let { return config.network.storageLimits.value(it).toString() }
        val coreSettings = config.display.coreSettings
        val visualSettings = config.display.visualSettings
        val messageListSettings = visualSettings.messageListSettings
        return when (key) {
            NetworkSettingKey.RemoteImageCacheSizeMiB.value -> config.network.remoteImageCacheSizeMiB.toString()
            "language" -> appLanguageManager.getAppLanguage()
            "messagelist_preview_lines" -> messageListSettings.previewLines.toString()
            "message_list_date_time_format" -> messageListSettings.dateTimeFormat.toString()
            "splitview_mode" -> coreSettings.splitViewMode.name
            "message_list_subject_font" -> LegacyMail.fontSizes.messageListSubject.toString()
            "message_list_sender_font" -> LegacyMail.fontSizes.messageListSender.toString()
            "message_list_date_font" -> LegacyMail.fontSizes.messageListDate.toString()
            "message_list_preview_font" -> LegacyMail.fontSizes.messageListPreview.toString()
            "message_view_account_name_font" -> LegacyMail.fontSizes.messageViewAccountName.toString()
            "message_view_sender_font" -> LegacyMail.fontSizes.messageViewSender.toString()
            "message_view_recipients_font" -> LegacyMail.fontSizes.messageViewRecipients.toString()
            "message_view_subject_font" -> LegacyMail.fontSizes.messageViewSubject.toString()
            "message_view_date_font" -> LegacyMail.fontSizes.messageViewDate.toString()
            "message_compose_input_font" -> LegacyMail.fontSizes.messageComposeInput.toString()
            else -> config.interaction.choiceValue(key) ?: defValue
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
        if (key == "theme") {
            setTheme(value)
            return
        }

        when (key) {
            NetworkSettingKey.RemoteImageCacheSizeMiB.value -> {
                val limit = value.toIntOrNull()?.takeIf { it in NETWORK_SETTINGS_REMOTE_IMAGE_CACHE_SIZES_MIB } ?: return
                generalSettingsManager.update { current ->
                    current.copy(network = current.network.copy(remoteImageCacheSizeMiB = limit))
                }
                return
            }

            "language" -> {
                skipSaveSettings = true
                appLanguageManager.setAppLanguage(value)
            }

            "messagelist_preview_lines" -> setMessageListPreviewLines(value.toInt())
            "message_list_date_time_format" -> updateMessageListDateTimeFormat(value)
            "splitview_mode" -> setSplitViewModel(SplitViewMode.valueOf(value.uppercase()))

            "message_list_subject_font" -> LegacyMail.fontSizes.messageListSubject = value.toInt()
            "message_list_sender_font" -> LegacyMail.fontSizes.messageListSender = value.toInt()
            "message_list_date_font" -> LegacyMail.fontSizes.messageListDate = value.toInt()
            "message_list_preview_font" -> LegacyMail.fontSizes.messageListPreview = value.toInt()
            "message_view_account_name_font" -> LegacyMail.fontSizes.messageViewAccountName = value.toInt()
            "message_view_sender_font" -> LegacyMail.fontSizes.messageViewSender = value.toInt()
            "message_view_recipients_font" -> LegacyMail.fontSizes.messageViewRecipients = value.toInt()
            "message_view_subject_font" -> LegacyMail.fontSizes.messageViewSubject = value.toInt()
            "message_view_date_font" -> LegacyMail.fontSizes.messageViewDate = value.toInt()
            "message_compose_input_font" -> LegacyMail.fontSizes.messageComposeInput = value.toInt()
            "swipe_action_right", "swipe_action_left", "post_remove_navigation", "post_mark_as_unread_navigation" ->
                return updateInteractionChoice(key, value)
            else -> return
        }

        saveSettings()
    }

    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? {
        val visualSettings = generalSettingsManager.getConfig().display.visualSettings
        return when (key) {
            "confirm_actions" -> {
                mutableSetOf<String>().apply {
                    val interactionSettings = generalSettingsManager.getConfig().interaction
                    if (interactionSettings.isConfirmDelete) add("delete")
                    if (interactionSettings.isConfirmDeleteStarred) add("delete_starred")
                    if (interactionSettings.isConfirmDeleteFromNotification) add("delete_notif")
                    if (interactionSettings.isConfirmSpam) add("spam")
                    if (interactionSettings.isConfirmDiscardMessage) add("discard")
                    if (interactionSettings.isConfirmMarkAllRead) add("mark_all_read")
                }
            }

            "messageview_visible_refile_actions" -> {
                mutableSetOf<String>().apply {
                    if (visualSettings.isMessageViewDeleteActionVisible) add("delete")
                    if (visualSettings.isMessageViewArchiveActionVisible) add("archive")
                    if (visualSettings.isMessageViewMoveActionVisible) add("move")
                    if (visualSettings.isMessageViewCopyActionVisible) add("copy")
                    if (visualSettings.isMessageViewSpamActionVisible) add("spam")
                }
            }

            else -> defValues
        }
    }

    override fun putStringSet(key: String, values: MutableSet<String>?) {
        val checkedValues = values ?: emptySet<String>()
        when (key) {
            "confirm_actions" -> {
                skipSaveSettings = true
                generalSettingsManager.update { settings ->
                    settings.copy(
                        interaction = settings.interaction.copy(
                            isConfirmDelete = "delete" in checkedValues,
                            isConfirmDeleteStarred = "delete_starred" in checkedValues,
                            isConfirmDeleteFromNotification = "delete_notif" in checkedValues,
                            isConfirmSpam = "spam" in checkedValues,
                            isConfirmDiscardMessage = "discard" in checkedValues,
                            isConfirmMarkAllRead = "mark_all_read" in checkedValues,
                        ),
                    )
                }
            }

            "messageview_visible_refile_actions" -> {
                skipSaveSettings = true
                generalSettingsManager.update { settings ->
                    settings.copy(
                        display = settings.display.copy(
                            visualSettings = settings.display.visualSettings.copy(
                                isMessageViewArchiveActionVisible = "archive" in checkedValues,
                                isMessageViewDeleteActionVisible = "delete" in checkedValues,
                                isMessageViewMoveActionVisible = "move" in checkedValues,
                                isMessageViewCopyActionVisible = "copy" in checkedValues,
                                isMessageViewSpamActionVisible = "spam" in checkedValues,
                            ),
                        ),
                    )
                }
            }

            else -> return
        }

        saveSettings()
    }

    private fun saveSettings() {
        if (skipSaveSettings) {
            skipSaveSettings = false
        } else {
            LegacyMail.saveSettingsAsync()
        }
    }

    private fun setTheme(value: String) {
        val mode = stringToAppTheme(value)
        val current = displayCoreSettings.getConfig()
        if (current.appTheme != mode) displayCoreSettings.save(current.copy(appTheme = mode))
    }

    private fun setMessageListPreviewLines(previewLines: Int) {
        skipSaveSettings = true
        generalSettingsManager.update { settings ->
            val displaySettings = settings.display
            settings.copy(
                display = displaySettings.copy(
                    visualSettings = displaySettings.visualSettings.copy(
                        messageListSettings = displaySettings.visualSettings.messageListSettings.copy(
                            previewLines = previewLines,
                        ),
                    ),
                ),
            )
        }
    }

    private fun setSplitViewModel(mode: SplitViewMode) {
        skipSaveSettings = true
        generalSettingsManager.update { settings ->
            settings.copy(
                display = settings.display.copy(
                    coreSettings = settings.display.coreSettings.copy(
                        splitViewMode = mode,
                    ),
                ),
            )
        }
    }

    private fun setIsShowUnifiedInbox(isShowUnifiedInbox: Boolean) {
        skipSaveSettings = true
        generalSettingsManager.update { settings ->
            settings.copy(
                display = settings.display.copy(
                    inboxSettings = settings.display.inboxSettings.copy(
                        isShowUnifiedInbox = isShowUnifiedInbox,
                    ),
                ),
            )
        }
    }

    private fun setDrawerExpandAllFolder(drawerExpandAllFolder: Boolean) {
        skipSaveSettings = true
        generalSettingsManager.update { settings ->
            settings.copy(
                display = settings.display.copy(
                    visualSettings = settings.display.visualSettings.copy(
                        drawerExpandAllFolder = drawerExpandAllFolder,
                    ),
                ),
            )
        }
    }

    private fun setIsShowCorrespondentNames(isShowCorrespondentNames: Boolean) {
        skipSaveSettings = true
        generalSettingsManager.update { settings ->
            val displaySettings = settings.display
            settings.copy(
                display = displaySettings.copy(
                    visualSettings = displaySettings.visualSettings.copy(
                        messageListSettings = displaySettings.visualSettings.messageListSettings.copy(
                            isShowCorrespondentNames = isShowCorrespondentNames,
                        ),
                    ),
                ),
            )
        }
    }

    private fun setIsMessageListSenderAboveSubject(isMessageListSenderAboveSubject: Boolean) {
        skipSaveSettings = true
        generalSettingsManager.update { settings ->
            settings.copy(
                display = settings.display.copy(
                    inboxSettings = settings.display.inboxSettings.copy(
                        isMessageListSenderAboveSubject = isMessageListSenderAboveSubject,
                    ),
                ),
            )
        }
    }

    private fun setIsShowContactName(isShowContactName: Boolean) {
        skipSaveSettings = true
        generalSettingsManager.update { settings ->
            val displaySettings = settings.display
            settings.copy(
                display = displaySettings.copy(
                    visualSettings = displaySettings.visualSettings.copy(
                        messageListSettings = displaySettings.visualSettings.messageListSettings.copy(
                            isShowContactName = isShowContactName,
                        ),
                    ),
                ),
            )
        }
    }

    private fun setIsShowContactPicture(isShowContactPicture: Boolean) {
        skipSaveSettings = true
        generalSettingsManager.update { settings ->
            val displaySettings = settings.display
            settings.copy(
                display = displaySettings.copy(
                    visualSettings = displaySettings.visualSettings.copy(
                        messageListSettings = displaySettings.visualSettings.messageListSettings.copy(
                            isShowContactPicture = isShowContactPicture,
                        ),
                    ),
                ),
            )
        }
    }

    private fun setIsColorizeMissingContactPictures(isColorizeMissingContactPictures: Boolean) {
        skipSaveSettings = true
        generalSettingsManager.update { settings ->
            val displaySettings = settings.display
            settings.copy(
                display = displaySettings.copy(
                    visualSettings = displaySettings.visualSettings.copy(
                        messageListSettings = displaySettings.visualSettings.messageListSettings.copy(
                            isColorizeMissingContactPictures = isColorizeMissingContactPictures,
                        ),
                    ),
                ),
            )
        }
    }

    private fun setIsUseBackgroundAsUnreadIndicator(isUseBackgroundAsUnreadIndicator: Boolean) {
        skipSaveSettings = true
        generalSettingsManager.update { settings ->
            val displaySettings = settings.display
            settings.copy(
                display = displaySettings.copy(
                    visualSettings = displaySettings.visualSettings.copy(
                        messageListSettings = displaySettings.visualSettings.messageListSettings.copy(
                            isUseBackgroundAsUnreadIndicator = isUseBackgroundAsUnreadIndicator,
                        ),
                    ),
                ),
            )
        }
    }

    private fun setIsThreadedViewEnabled(isThreadedViewEnabled: Boolean) {
        skipSaveSettings = true
        generalSettingsManager.update { settings ->
            settings.copy(
                display = settings.display.copy(
                    inboxSettings = settings.display.inboxSettings.copy(
                        isThreadedViewEnabled = isThreadedViewEnabled,
                    ),
                ),
            )
        }
    }

    private fun setIsAutoFitWidth(isAutoFitWidth: Boolean) {
        skipSaveSettings = true
        generalSettingsManager.update { settings ->
            settings.copy(
                display = settings.display.copy(
                    visualSettings = settings.display.visualSettings.copy(
                        isAutoFitWidth = isAutoFitWidth,
                    ),
                ),
            )
        }
    }

    private fun setIsDebugLoggingEnabled(isDebugLoggingEnabled: Boolean) {
        skipSaveSettings = true
        generalSettingsManager.update { settings ->
            settings.copy(
                debugging = settings.debugging.copy(
                    isDebugLoggingEnabled = isDebugLoggingEnabled,
                ),
            )
        }
    }

    private fun setIsSyncLoggingEnabled(isSyncLoggingEnabled: Boolean) {
        skipSaveSettings = true
        generalSettingsManager.update { settings ->
            settings.copy(
                debugging = settings.debugging.copy(
                    isSyncLoggingEnabled = isSyncLoggingEnabled,
                ),
            )
        }
    }

    private fun setIsIncognitoKeyboardEnabled(isIncognitoKeyboardEnabled: Boolean) {
        skipSaveSettings = true
        generalSettingsManager.update { settings ->
            settings.copy(
                privacy = settings.privacy.copy(
                    isIncognitoKeyboardEnabled = isIncognitoKeyboardEnabled,
                ),
            )
        }
    }

    /**
     * Compare against the displayed choice while the owner admits the write. A stale wheel cannot replace an
     * independently updated choice, and the caller always rebinds the current owner value.
     */
    internal fun commitInteractionChoice(key: String, expected: String, value: String) {
        val storageKey = when (key) {
            "swipe_action_right" -> InteractionSettingKey.SwipeActionRight
            "swipe_action_left" -> InteractionSettingKey.SwipeActionLeft
            "post_remove_navigation" -> InteractionSettingKey.MessageViewPostDeleteAction
            "post_mark_as_unread_navigation" -> InteractionSettingKey.MessageViewPostMarkAsRead
            else -> error("Unknown interaction choice: $key")
        }
        interactionOwner.updateChoice(storageKey) { current ->
            if (current.choiceValue(key) == expected) current.withChoice(key, value) else current
        }
    }

    private fun updateInteractionChoice(key: String, value: String) {
        generalSettingsManager.update { settings -> settings.copy(interaction = settings.interaction.withChoice(key, value)) }
    }

    private fun InteractionSettings.withChoice(key: String, value: String): InteractionSettings = when (key) {
        "swipe_action_right" -> copy(swipeActions = swipeActions.copy(rightAction = stringToSwipeAction(value)))
        "swipe_action_left" -> copy(swipeActions = swipeActions.copy(leftAction = stringToSwipeAction(value)))
        "post_remove_navigation" -> copy(messageViewPostRemoveNavigation = value)
        "post_mark_as_unread_navigation" ->
            copy(messageViewPostMarkAsUnreadNavigation = PostMarkAsUnreadNavigation.valueOf(value))
        else -> error("Unknown interaction choice: $key")
    }

    private fun InteractionSettings.choiceValue(key: String): String? = when (key) {
        "swipe_action_right" -> swipeActionToString(swipeActions.rightAction)
        "swipe_action_left" -> swipeActionToString(swipeActions.leftAction)
        "post_remove_navigation" -> messageViewPostRemoveNavigation
        "post_mark_as_unread_navigation" -> messageViewPostMarkAsUnreadNavigation.name
        else -> null
    }

    private fun appThemeToString(theme: AppTheme) = when (theme) {
        AppTheme.LIGHT -> "light"
        AppTheme.DARK -> "dark"
        AppTheme.FOLLOW_SYSTEM -> "follow_system"
    }

    private fun stringToAppTheme(theme: String?) = when (theme) {
        "light" -> AppTheme.LIGHT
        "dark" -> AppTheme.DARK
        "follow_system" -> AppTheme.FOLLOW_SYSTEM
        else -> throw AssertionError()
    }

    private fun swipeActionToString(action: SwipeAction) = when (action) {
        SwipeAction.None -> "none"
        SwipeAction.ToggleSelection -> "toggle_selection"
        SwipeAction.ToggleRead -> "toggle_read"
        SwipeAction.ToggleStar -> "toggle_star"
        SwipeAction.Archive, SwipeAction.ArchiveDisabled, SwipeAction.ArchiveSetupArchiveFolder -> "archive"
        SwipeAction.Delete -> "delete"
        SwipeAction.Spam -> "spam"
        SwipeAction.Move -> "move"
    }

    private fun stringToSwipeAction(action: String) = when (action) {
        "none" -> SwipeAction.None
        "toggle_selection" -> SwipeAction.ToggleSelection
        "toggle_read" -> SwipeAction.ToggleRead
        "toggle_star" -> SwipeAction.ToggleStar
        "archive" -> SwipeAction.Archive
        "delete" -> SwipeAction.Delete
        "spam" -> SwipeAction.Spam
        "move" -> SwipeAction.Move
        else -> throw AssertionError()
    }

    private fun updateMessageListDateTimeFormat(value: String) {
        skipSaveSettings = true
        generalSettingsManager.update { settings ->
            settings.copy(
                display = settings.display.copy(
                    visualSettings = settings.display.visualSettings.copy(
                        messageListSettings = settings.display.visualSettings.messageListSettings.copy(
                            dateTimeFormat = MessageListDateTimeFormat.valueOf(value),
                        ),
                    ),
                ),
            )
        }
    }

}
