package app.smallthings.email.legacy.preferences

import app.smallthings.email.core.preference.GeneralSettingsManager

internal class AccountSettingsUpgrader(
    private val identitySettingsUpgrader: IdentitySettingsUpgrader,
    private val folderSettingsUpgrader: FolderSettingsUpgrader,
    private val serverSettingsUpgrader: ServerSettingsUpgrader,
    private val latestVersion: Int = Settings.VERSION,
    private val settingsDescriptions: SettingsDescriptions = AccountSettingsDescriptions.SETTINGS,
    private val upgraders: Map<Int, SettingsUpgrader> = AccountSettingsDescriptions.UPGRADERS,
    private val combinedUpgraders: Map<Int, CombinedSettingsUpgraderFactory> = CombinedSettingsUpgraders.UPGRADERS,
    private val generalSettingsManager: GeneralSettingsManager,
) {

    fun upgrade(contentVersion: Int, account: ValidatedSettings.Account): ValidatedSettings.Account {
        if (contentVersion == latestVersion) return account
        val versions = IntArray(Math.addExact(1, combinedUpgraders.size))
        versions[0] = contentVersion
        combinedUpgraders.keys.forEachIndexed { index, version -> versions[index + 1] = version }
        val stages = BackupPolicy.project(1001, latestVersion, versions)
        check(stages.size % 3 == 0)
        val last = Settings.Replay()
        var current = account
        for (offset in stages.indices step 3) {
            val from = stages[offset]
            val target = stages[offset + 1]
            if (stages[offset + 2] == 1) {
                current = combinedUpgraders[target]!!.invoke().upgrade(current)
            }
            current = current.copy(
                settings = SettingsUpgradeHelper.upgradeToVersion(
                    target, from, upgraders, settingsDescriptions, current.settings, generalSettingsManager, last,
                ),
                incoming = serverSettingsUpgrader.upgrade(target, from, current.incoming, last),
                outgoing = serverSettingsUpgrader.upgrade(target, from, current.outgoing, last),
                identities = current.identities.map { identitySettingsUpgrader.upgrade(target, from, it, last) },
                folders = current.folders.map { folderSettingsUpgrader.upgrade(target, from, it, last) },
            )
        }
        return current
    }
}
