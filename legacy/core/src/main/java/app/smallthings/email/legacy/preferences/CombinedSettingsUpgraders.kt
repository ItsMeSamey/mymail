package app.smallthings.email.legacy.preferences

import app.smallthings.email.legacy.preferences.upgrader.CombinedSettingsUpgraderTo100
import app.smallthings.email.legacy.preferences.upgrader.CombinedSettingsUpgraderTo104
import app.smallthings.email.legacy.preferences.upgrader.CombinedSettingsUpgraderTo96
import app.smallthings.email.legacy.preferences.upgrader.CombinedSettingsUpgraderTo98
import app.smallthings.email.legacy.preferences.upgrader.CombinedSettingsUpgraderTo99

internal typealias CombinedSettingsUpgraderFactory = () -> CombinedSettingsUpgrader

@Suppress("MagicNumber")
internal object CombinedSettingsUpgraders {
    val UPGRADERS = mapOf<Int, CombinedSettingsUpgraderFactory>(
        96 to ::CombinedSettingsUpgraderTo96,
        98 to ::CombinedSettingsUpgraderTo98,
        99 to ::CombinedSettingsUpgraderTo99,
        100 to ::CombinedSettingsUpgraderTo100,
        104 to ::CombinedSettingsUpgraderTo104,
    )
}
