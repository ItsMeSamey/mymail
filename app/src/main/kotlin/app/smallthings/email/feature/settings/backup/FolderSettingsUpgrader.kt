package app.smallthings.email.legacy.preferences

import app.smallthings.email.core.preference.GeneralSettingsManager

internal class FolderSettingsUpgrader(
    private val settingsDescriptions: SettingsDescriptions = FolderSettingsDescriptions.SETTINGS,
    private val upgraders: Map<Int, SettingsUpgrader> = FolderSettingsDescriptions.UPGRADERS,
    private val generalSettingsManager: GeneralSettingsManager,
) {
    fun upgrade(
        targetVersion: Int,
        contentVersion: Int,
        folder: ValidatedSettings.Folder,
        last: Settings.Replay? = null,
    ): ValidatedSettings.Folder = if (contentVersion == targetVersion) folder else folder.copy(
        settings = SettingsUpgradeHelper.upgradeToVersion(
            targetVersion, contentVersion, upgraders, settingsDescriptions, folder.settings, generalSettingsManager, last,
        ),
    )
}
