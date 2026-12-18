package app.smallthings.email.android.dev

import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.compat.autodiscovery.api.AutoDiscovery
import org.koin.core.module.Module
import org.koin.core.qualifier.named

fun Module.developmentModuleAdditions() {
    single<Map<String, BackendFactory>>(named("developmentBackends")) {
        mapOf("demo" to DemoBackendFactory(backendStorageFactory = get()))
    }
    single<List<AutoDiscovery>>(named("extraAutoDiscoveries")) {
        emptyList()
    }
}
