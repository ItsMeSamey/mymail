package app.smallthings.email.legacy.preferences

internal class GeneralSettingsUpgrader {
    fun upgrade(contentVersion: Int, internalSettings: InternalSettingsMap): InternalSettingsMap {
        if (contentVersion == Settings.VERSION) {
            return internalSettings
        }

        val upgradedSettings = GeneralSettingsDescriptions.upgrade(contentVersion, internalSettings).toMutableMap()
        // Older backups never included these choices. Do not replace the destination's values
        // with defaults synthesized by the generic schema upgrader.
        for (key in OPTIONAL_INTERACTION_SETTINGS) {
            if (key !in internalSettings) upgradedSettings.remove(key)
        }
        return upgradedSettings
    }
}

private val OPTIONAL_INTERACTION_SETTINGS = setOf("incognitoKeyboard", "messageActionsOrder", "messageActionsCutoff")
