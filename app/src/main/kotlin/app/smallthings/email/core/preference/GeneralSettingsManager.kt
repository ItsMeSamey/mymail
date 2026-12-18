package app.smallthings.email.core.preference

import kotlinx.coroutines.flow.Flow

/**
 * Retrieve and modify general settings.
 *
 */
interface GeneralSettingsManager : PreferenceManager<GeneralSettings> {
    /** Admits a short settings transformation against the latest effective configuration. */
    fun update(updater: (GeneralSettings) -> GeneralSettings) {
        save(updater(getConfig()))
    }

    @Deprecated(
        message = "Use PreferenceManager<GeneralSettings>.getConfig() instead",
        replaceWith = ReplaceWith(
            expression = "getConfig()",
        ),
    )
    fun getSettings(): GeneralSettings

    @Deprecated(
        message = "Use PreferenceManager<GeneralSettings>.getConfigFlow() instead",
        replaceWith = ReplaceWith(
            expression = "getConfigFlow()",
        ),
    )
    fun getSettingsFlow(): Flow<GeneralSettings>
}
