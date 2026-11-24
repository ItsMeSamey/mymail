package app.smallthings.email.legacy.preferences

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettings
import app.smallthings.email.core.preference.display.inboxSettings.DisplayInboxSettingsPreferenceManager
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettings
import app.smallthings.email.core.preference.display.visualSettings.DisplayVisualSettingsPreferenceManager
import app.smallthings.email.core.preference.update
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawerExternalContract.DrawerConfig

internal class DefaultDrawerConfigManager(
    private val displayInboxSettingsPreferenceManager: DisplayInboxSettingsPreferenceManager,
    private val displayVisualSettingsPreferenceManager: DisplayVisualSettingsPreferenceManager,
) : DrawerConfigManager {
    private fun drawerConfig(inbox: DisplayInboxSettings, visual: DisplayVisualSettings) = DrawerConfig(
        showStarredCount = inbox.isShowStarredCount,
        showUnifiedFolders = inbox.isShowUnifiedInbox,
        expandAllFolder = visual.drawerExpandAllFolder,
    )

    override fun save(config: DrawerConfig) {
        displayInboxSettingsPreferenceManager.update {
            it.copy(
                isShowStarredCount = config.showStarredCount,
                isShowUnifiedInbox = config.showUnifiedFolders,
            )
        }
        displayVisualSettingsPreferenceManager.update {
            it.copy(drawerExpandAllFolder = config.expandAllFolder)
        }
    }

    override fun getConfig(): DrawerConfig = drawerConfig(
        displayInboxSettingsPreferenceManager.getConfig(),
        displayVisualSettingsPreferenceManager.getConfig(),
    )

    override fun getConfigFlow(): Flow<DrawerConfig> = combine(
        displayInboxSettingsPreferenceManager.getConfigFlow(),
        displayVisualSettingsPreferenceManager.getConfigFlow(),
        ::drawerConfig,
    ).distinctUntilChanged()
}
