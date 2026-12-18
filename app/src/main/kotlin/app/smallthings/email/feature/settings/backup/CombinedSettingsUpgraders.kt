package app.smallthings.email.legacy.preferences

internal typealias CombinedSettingsUpgraderFactory = () -> CombinedSettingsUpgrader

internal object CombinedSettingsUpgraders {
    val UPGRADERS = BackupPolicy.combinedHooks()
}
