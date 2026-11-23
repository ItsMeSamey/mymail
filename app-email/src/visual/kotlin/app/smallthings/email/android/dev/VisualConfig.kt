package app.smallthings.email.android.dev

import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.compat.autodiscovery.api.AutoDiscovery
import app.smallthings.email.compat.backend.demo.DemoBackend
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.backend.api.Backend
import org.koin.core.module.Module
import org.koin.core.qualifier.named

/** Only bundled offline demo storage is added to the isolated visual application. */
fun Module.developmentModuleAdditions() {
    single<Map<String, BackendFactory>>(named("developmentBackends")) {
        mapOf("demo" to VisualDemoBackendFactory(backendStorageFactory = get()))
    }
    single<List<AutoDiscovery>>(named("extraAutoDiscoveries")) {
        emptyList()
    }
}

private class VisualDemoBackendFactory(
    private val backendStorageFactory: BackendStorageFactory,
) : BackendFactory {
    override fun createBackend(accountId: AccountId): Backend =
        DemoBackend(backendStorageFactory.createBackendStorage(accountId))
}
