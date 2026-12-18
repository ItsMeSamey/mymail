package app.smallthings.email.legacy.preferences

import app.smallthings.email.legacy.preferences.Settings.SettingsDescription
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.legacy.logging.Log

private const val TAG = "SettingsUpgradeHelper"

internal object SettingsUpgradeHelper {
    /**
     * Upgrade settings using the settings structure and/or special upgrade code.
     *
     * @param version
     *   The content version of the settings in `settings`.
     * @param upgraders
     *   A map of [SettingsUpgrader]s for nontrivial settings upgrades.
     * @param settingsDescriptions
     *   The structure describing the different settings, possibly containing multiple versions.
     * @param settings
     *   The validated settings as returned by [Settings.validate].
     *
     * @return The upgraded settings.
     */
    @JvmStatic
    fun upgrade(
        version: Int,
        upgraders: Map<Int, SettingsUpgrader>,
        settingsDescriptions: SettingsDescriptions,
        settings: Map<String, Any?>,
        generalSettingsManager: GeneralSettingsManager,
    ): Map<String, Any?> {
        return upgradeToVersion(
            Settings.VERSION,
            version,
            upgraders,
            settingsDescriptions,
            settings,
            generalSettingsManager,
        )
    }

    fun upgradeToVersion(
        targetVersion: Int,
        version: Int,
        upgraders: Map<Int, SettingsUpgrader>,
        settingsDescriptions: SettingsDescriptions,
        settings: Map<String, Any?>,
        generalSettingsManager: GeneralSettingsManager,
        last: Settings.Replay? = null,
    ): Map<String, Any?> {
        val upgradedSettings = settings.toMutableMap()

        if (version + 1 > targetVersion) return upgradedSettings
        val steps = Settings.plan(settingsDescriptions, version, targetVersion, upgraders.keys, last)
        val keys = settingsDescriptions.keys.toList()
        for (step in steps) {
            val toVersion = (step ushr 32).toInt()
            val op = step.toInt()
            if (op == 0) {
                upgraders.getValue(toVersion).upgrade(upgradedSettings)
                continue
            }
            val name = keys[(op ushr 1) - 1]
            if (op and 1 != 0) {
                upgradedSettings.remove(name)
                Log.v(TAG, "Removed setting '%s'", name)
            } else if (name !in upgradedSettings) {
                // A hook may already have supplied a value, including null.
                val description = settingsDescriptions.getValue(name)[toVersion]
                    ?: throw AssertionError("First version of a setting must be non-null!")
                upgradeSettingInsertDefault(upgradedSettings, name, description, generalSettingsManager)
            }
        }
        return upgradedSettings
    }

    private fun <T> upgradeSettingInsertDefault(
        mutableSettings: MutableMap<String, Any?>,
        settingName: String,
        settingDescription: SettingsDescription<T>,
        generalSettingsManager: GeneralSettingsManager,
    ) {
        val defaultValue = settingDescription.getDefaultValue()
        mutableSettings[settingName] = defaultValue

        if (generalSettingsManager.getConfig().debugging.isDebugLoggingEnabled) {
            val prettyValue = settingDescription.toPrettyString(defaultValue)
            Log.v(TAG, "Added new setting '%s' with default value '%s'", settingName, prettyValue)
        }
    }
}
