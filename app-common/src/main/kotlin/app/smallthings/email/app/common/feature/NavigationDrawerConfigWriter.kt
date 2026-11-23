package app.smallthings.email.app.common.feature

import app.smallthings.email.legacy.preferences.DrawerConfigManager
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawerExternalContract
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawerExternalContract.DrawerConfig

internal class NavigationDrawerConfigWriter(
    private val drawerConfigManager: DrawerConfigManager,
) : NavigationDrawerExternalContract.DrawerConfigWriter {
    override fun writeDrawerConfig(drawerConfig: DrawerConfig) {
        drawerConfigManager.save(drawerConfig)
    }
}
