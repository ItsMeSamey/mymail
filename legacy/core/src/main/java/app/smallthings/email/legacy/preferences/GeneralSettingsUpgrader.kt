package app.smallthings.email.legacy.preferences

internal class GeneralSettingsUpgrader {
    fun upgrade(contentVersion: Int, internalSettings: InternalSettingsMap): InternalSettingsMap {
        if (contentVersion == Settings.VERSION) {
            return internalSettings
        }

        val upgradedSettings = GeneralSettingsDescriptions.upgrade(contentVersion, internalSettings).toMutableMap()
        // An older backup can predate these choices. Preserve the destination's values when
        // the generic schema upgrader would otherwise synthesize defaults.
        for (key in OPTIONAL_INTERACTION_SETTINGS) {
            if (key !in internalSettings) upgradedSettings.remove(key)
        }
        return upgradedSettings
    }
}

private val OPTIONAL_INTERACTION_SETTINGS = setOf(
    "incognitoKeyboard",
    "messageActionsOrder",
    "messageActionsCutoff",
    "messageViewPostMarkAsUnreadAction",
    "threadedView",
    "useBackgroundAsUnreadIndicator",
)
