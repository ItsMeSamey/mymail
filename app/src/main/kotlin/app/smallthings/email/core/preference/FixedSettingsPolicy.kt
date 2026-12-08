package app.smallthings.email.core.preference

import app.smallthings.email.core.preference.debugging.DebuggingSettings
import app.smallthings.email.core.preference.display.coreSettings.DISPLAY_SETTINGS_DEFAULT_APP_LANGUAGE
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettings
import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettings
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettings
import app.smallthings.email.core.preference.display.visualSettings.message.list.DisplayMessageListSettingKey
import app.smallthings.email.core.preference.display.visualSettings.message.list.DisplayMessageListSettings
import app.smallthings.email.core.preference.display.visualSettings.message.list.UiDensity
import app.smallthings.email.core.preference.interaction.InteractionSettings
import app.smallthings.email.core.preference.network.NetworkSettings
import app.smallthings.email.core.preference.notification.NotificationPreference

/**
 * Product choices enforced below the UI, including imported and previously stored preferences.
 * Legacy wire keys remain readable and are written with the supported values.
 */
object FixedSettingsPolicy {
    // Backup v30 records individual direct toolbar shortcuts. Refile owns its supported actions in a submenu.
    internal val readerShortcutValues = mapOf(
        "messageViewDeleteActionVisible" to true,
        "messageViewArchiveActionVisible" to false,
        "messageViewMoveActionVisible" to false,
        "messageViewCopyActionVisible" to false,
        "messageViewSpamActionVisible" to false,
    )

    fun normalize(settings: DisplayCoreSettings): DisplayCoreSettings = settings.copy(
        appLanguage = DISPLAY_SETTINGS_DEFAULT_APP_LANGUAGE,
        fixedMessageViewTheme = true,
        messageViewTheme = SubTheme.USE_GLOBAL,
        messageComposeTheme = SubTheme.USE_GLOBAL,
    )

    fun normalize(settings: DisplayVisualSettings): DisplayVisualSettings = settings.copy(
        animationPreference = AnimationPreference.FOLLOW_SYSTEM,
        isUseMessageViewFixedWidthFont = false,
        bodyContentType = BodyContentType.TEXT_HTML,
        messageListSettings = normalize(settings.messageListSettings),
    )

    fun normalize(settings: DisplayInboxSettings): DisplayInboxSettings = settings.copy(
        isShowComposeButtonOnMessageList = true,
        isShowStarredCount = true,
        isShowMessageListStars = true,
    )

    fun normalize(settings: DisplayMessageListSettings): DisplayMessageListSettings =
        settings.copy(uiDensity = UiDensity.Compact, isChangeContactNameColor = false)

    fun normalize(settings: NetworkSettings): NetworkSettings = settings.copy(backgroundOps = BackgroundOps.ALWAYS)

    fun normalize(settings: InteractionSettings): InteractionSettings = settings.copy(useVolumeKeysForNavigation = false)

    fun normalize(settings: NotificationPreference): NotificationPreference = settings.copy(
        isQuietTimeEnabled = false,
        isNotificationDuringQuietTimeEnabled = true,
        isSummaryDeleteActionEnabled = true,
        isShowContactPictureInNotification = true,
        lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
    )

    fun normalize(settings: DebuggingSettings, isDebugBuild: Boolean): DebuggingSettings =
        if (isDebugBuild) settings.copy(isSensitiveLoggingEnabled = false) else DebuggingSettings(
            isDebugLoggingEnabled = false,
            isSyncLoggingEnabled = false,
            isSensitiveLoggingEnabled = false,
        )

    /** String representation used by the existing storage and settings backup converters. */
    fun storageValues(isDebugBuild: Boolean): Map<String, String> = buildMap {
        put("language", DISPLAY_SETTINGS_DEFAULT_APP_LANGUAGE)
        put("fixedMessageViewTheme", "true")
        put("messageViewTheme", SubTheme.USE_GLOBAL.name)
        put("messageComposeTheme", SubTheme.USE_GLOBAL.name)
        put("animations", AnimationPreference.FOLLOW_SYSTEM.name)
        put("messageListDensity", UiDensity.Compact.name)
        put("showUnifiedInbox", "true")
        put(DisplayMessageListSettingKey.UseBackgroundAsUnreadIndicator.value, "true")
        put("showComposeButtonOnMessageList", "true")
        put("showStarredCount", "true")
        put("messageListStars", "true")
        put("colorizeMissingContactPictures", "true")
        readerShortcutValues.forEach { (key, value) -> put(key, value.toString()) }
        put("messageViewFixedWidthFont", "false")
        put("messageViewBodyContentType", BodyContentType.TEXT_HTML.name)
        put("changeRegisteredNameColor", "false")
        put("backgroundOperations", BackgroundOps.ALWAYS.name)
        put("useVolumeKeysForNavigation", "false")
        put("quietTimeEnabled", "false")
        put("notificationDuringQuietTimeEnabled", "true")
        put("isSummaryDeleteActionEnabled", "true")
        put("showContactPictureInNotification", "true")
        put("lockScreenNotificationVisibility", LockScreenNotificationVisibility.MESSAGE_COUNT.name)
        put("enableSensitiveLogging", "false")
        if (!isDebugBuild) {
            put("enableDebugLogging", "false")
            put("enableSyncDebugLogging", "false")
        }
    }
}
