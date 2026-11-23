package app.smallthings.email.feature.navigation.drawer.dropdown.domain.usecase

import kotlinx.coroutines.flow.Flow
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawerExternalContract.DrawerConfig
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawerExternalContract.DrawerConfigLoader
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.DomainContract.UseCase

internal class GetDrawerConfig(
    private val configLoader: DrawerConfigLoader,
) : UseCase.GetDrawerConfig {
    override operator fun invoke(): Flow<DrawerConfig> {
        return configLoader.loadDrawerConfigFlow()
    }
}
