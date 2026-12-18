package app.smallthings.email.core.preference.display

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.preference.display.coreSettings.DisplayCoreSettingsPreferenceManager
import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettingsPreferenceManager
import app.smallthings.email.core.preference.display.miscSettings.DisplayMiscSettingsPreferenceManager
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettingsPreferenceManager

private const val TAG = "DefaultDisplaySettingsPreferenceManager"

class DefaultDisplaySettingsPreferenceManager(
    private val logger: Logger,
    private val coreSettingsPreferenceManager: DisplayCoreSettingsPreferenceManager,
    private val inboxSettingsPreferenceManager: DisplayInboxSettingsPreferenceManager,
    private val visualSettingsPreferenceManager: DisplayVisualSettingsPreferenceManager,
    private val miscSettingsPreferenceManager: DisplayMiscSettingsPreferenceManager,
) : DisplaySettingsPreferenceManager {
    override fun getConfig(): DisplaySettings = DisplaySettings(
        coreSettings = coreSettingsPreferenceManager.getConfig(),
        inboxSettings = inboxSettingsPreferenceManager.getConfig(),
        visualSettings = visualSettingsPreferenceManager.getConfig(),
        miscSettings = miscSettingsPreferenceManager.getConfig(),
    )

    override fun getConfigFlow(): Flow<DisplaySettings> = combine(
        coreSettingsPreferenceManager.getConfigFlow(),
        inboxSettingsPreferenceManager.getConfigFlow(),
        visualSettingsPreferenceManager.getConfigFlow(),
        miscSettingsPreferenceManager.getConfigFlow(),
        ::DisplaySettings,
    )

    override fun save(config: DisplaySettings) {
        logger.debug(TAG) { "save() called with: config = $config" }
        coreSettingsPreferenceManager.save(config.coreSettings)
        inboxSettingsPreferenceManager.save(config.inboxSettings)
        visualSettingsPreferenceManager.save(config.visualSettings)
        miscSettingsPreferenceManager.save(config.miscSettings)
    }
}
