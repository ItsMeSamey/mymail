package app.smallthings.email.app.common.feature

import app.smallthings.email.legacy.preferences.DrawerConfigManager
import kotlinx.coroutines.flow.Flow
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawerExternalContract

internal class NavigationDrawerConfigLoader(private val drawerConfigManager: DrawerConfigManager) :
    NavigationDrawerExternalContract.DrawerConfigLoader {
    override fun loadDrawerConfigFlow(): Flow<NavigationDrawerExternalContract.DrawerConfig> {
        return drawerConfigManager.getConfigFlow()
    }
}
