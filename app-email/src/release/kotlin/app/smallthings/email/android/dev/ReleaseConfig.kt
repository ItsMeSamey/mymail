package app.smallthings.email.android.dev

import app.smallthings.email.compat.autodiscovery.api.AutoDiscovery
import app.smallthings.email.backend.api.BackendFactory
import org.koin.core.module.Module
import org.koin.core.qualifier.named

fun Module.developmentModuleAdditions() {
    single<Map<String, BackendFactory>>(named("developmentBackends")) {
        emptyMap()
    }
    single<List<AutoDiscovery>>(named("extraAutoDiscoveries")) {
        emptyList()
    }
}
