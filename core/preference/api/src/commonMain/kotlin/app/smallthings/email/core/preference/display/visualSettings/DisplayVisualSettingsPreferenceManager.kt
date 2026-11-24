package app.smallthings.email.core.preference.display.visualSettings

import app.smallthings.email.core.preference.PreferenceManager

enum class DisplayVisualSettingKey(val value: String) {

    Animation("animations"),
    MessageViewFixedWidthFont("messageViewFixedWidthFont"),
    AutoFitWidth("autofitWidth"),
    MessageViewBodyContentType("messageViewBodyContentType"),
    DrawerExpandAllFolder("drawerExpandAllFolder"),
    MessageViewArchiveActionVisible("messageViewArchiveActionVisible"),
    MessageViewDeleteActionVisible("messageViewDeleteActionVisible"),
    MessageViewMoveActionVisible("messageViewMoveActionVisible"),
    MessageViewCopyActionVisible("messageViewCopyActionVisible"),
    MessageViewSpamActionVisible("messageViewSpamActionVisible"),
}

interface DisplayVisualSettingsPreferenceManager : PreferenceManager<DisplayVisualSettings> {
    /** Saves the visual values without replacing separately stored message-list preferences. */
    fun saveVisualSettings(config: DisplayVisualSettings)

    /** Applies only the changed visual keys; nested message-list preferences have their own writer. */
    fun saveVisualSettingsChanges(previous: DisplayVisualSettings, next: DisplayVisualSettings) = saveVisualSettings(next)
}
