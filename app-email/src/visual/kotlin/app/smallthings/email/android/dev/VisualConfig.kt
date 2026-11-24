package app.smallthings.email.android.dev

import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.compat.autodiscovery.api.AutoDiscovery
import app.smallthings.email.compat.backend.demo.DemoBackend
import app.smallthings.email.app.common.core.configstore.appCommonConfigStoreModule
import app.smallthings.email.core.featureflag.inject.qualifier.InjectQualifier
import app.smallthings.email.core.featureflag.provider.CatalogFeatureFlagProvider
import app.smallthings.email.core.featureflag.provider.RuntimeDebugOverrideFeatureFlagProvider
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.backend.api.Backend
import org.koin.core.module.Module
import org.koin.core.qualifier.named

/** Exercise debug settings against this application's own storage and bundled offline backend. */
fun Module.developmentModuleAdditions() {
    includes(appCommonConfigStoreModule)
    single { RuntimeDebugOverrideFeatureFlagProvider(configStore = get(), logger = get()) }
    single<CatalogFeatureFlagProvider>(named(InjectQualifier.InMemory)) {
        get<RuntimeDebugOverrideFeatureFlagProvider>()
    }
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
