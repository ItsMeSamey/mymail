package app.smallthings.email.legacy.preferences

internal class GeneralSettingsUpgrader {
    fun upgrade(contentVersion: Int, internalSettings: InternalSettingsMap): InternalSettingsMap {
        if (contentVersion == Settings.VERSION) {
            return internalSettings
        }

        val upgradedSettings = GeneralSettingsDescriptions.upgrade(contentVersion, internalSettings).toMutableMap()
        BackupPolicy.preserve(contentVersion, internalSettings, upgradedSettings)
        return upgradedSettings
    }
}
