package app.smallthings.email.legacy.preferences

import app.smallthings.email.core.preference.GeneralSettingsManager

internal class ServerSettingsUpgrader(
    private val settingsDescriptions: SettingsDescriptions = ServerSettingsDescriptions.SETTINGS,
    private val upgraders: Map<Int, SettingsUpgrader> = ServerSettingsDescriptions.UPGRADERS,
    private val generalSettingsManager: GeneralSettingsManager,
) {
    fun upgrade(
        targetVersion: Int,
        contentVersion: Int,
        server: ValidatedSettings.Server,
        last: Settings.Replay? = null,
    ): ValidatedSettings.Server = if (contentVersion == targetVersion) server else server.copy(
        settings = SettingsUpgradeHelper.upgradeToVersion(
            targetVersion, contentVersion, upgraders, settingsDescriptions, server.settings, generalSettingsManager, last,
        ),
    )
}
