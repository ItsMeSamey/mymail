package app.smallthings.email.feature.navigation.drawer.dropdown.domain.usecase

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawerExternalContract
import app.smallthings.email.feature.navigation.drawer.api.NavigationDrawerExternalContract.DrawerConfigWriter
import app.smallthings.email.feature.navigation.drawer.dropdown.domain.DomainContract.UseCase

internal class SaveDrawerConfig(
    private val drawerConfigWriter: DrawerConfigWriter,
) : UseCase.SaveDrawerConfig {
    override fun invoke(drawerConfig: NavigationDrawerExternalContract.DrawerConfig): Flow<Unit> {
        return flow {
            emit(drawerConfigWriter.writeDrawerConfig(drawerConfig))
        }
    }
}
