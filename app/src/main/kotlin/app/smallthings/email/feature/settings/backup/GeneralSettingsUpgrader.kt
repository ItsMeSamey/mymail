package app.smallthings.email.legacy.preferences

internal class GeneralSettingsUpgrader {
    fun upgrade(contentVersion: Int, internalSettings: InternalSettingsMap): InternalSettingsMap {
        if (contentVersion == Settings.VERSION) {
            return internalSettings
        }

        val upgradedSettings = GeneralSettingsDescriptions.upgrade(contentVersion, internalSettings).toMutableMap()
        // An older backup can predate these choices. Preserve the destination's values when
        // the generic schema upgrader would otherwise synthesize defaults.
        for (key in OPTIONAL_SETTINGS) {
            if (key !in internalSettings) upgradedSettings.remove(key)
        }
        // Version 31 introduced the percentage key. The generic upgrader inserts its
        // default even when the old font was absent, which would replace the destination value.
        if (contentVersion < FONT_PERCENT_VERSION && "fontSizeMessageViewContent" !in internalSettings) {
            upgradedSettings.remove("fontSizeMessageViewContentPercent")
        }
        return upgradedSettings
    }
}

private const val FONT_PERCENT_VERSION = 31

private val OPTIONAL_SETTINGS = setOf(
    "renderedMessageCacheSizeMiB",
    "incognitoKeyboard",
    "messageActionsOrder",
    "messageActionsCutoff",
    "messageViewPostMarkAsUnreadAction",
    "readerReplyForwardMode",
    "splitViewMode",
    "threadedView",
    "useBackgroundAsUnreadIndicator",
)
