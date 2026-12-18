package app.smallthings.email.android.dev

import app.smallthings.email.compat.autodiscovery.api.AutoDiscovery
import app.smallthings.email.compat.autodiscovery.demo.DemoAutoDiscovery
import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.app.common.core.configstore.appCommonConfigStoreModule
import app.smallthings.email.core.featureflag.inject.qualifier.InjectQualifier
import app.smallthings.email.core.featureflag.provider.CatalogFeatureFlagProvider
import app.smallthings.email.core.featureflag.provider.RuntimeDebugOverrideFeatureFlagProvider
import org.koin.core.module.Module
import org.koin.core.qualifier.named

fun Module.developmentModuleAdditions() {
    includes(appCommonConfigStoreModule)

    single {
        DemoBackendFactory(
            backendStorageFactory = get(),
        )
    }
    single<Map<String, BackendFactory>>(named("developmentBackends")) {
        mapOf("demo" to get<DemoBackendFactory>())
    }
    single<List<AutoDiscovery>>(named("extraAutoDiscoveries")) {
        listOf(DemoAutoDiscovery())
    }
    single {
        RuntimeDebugOverrideFeatureFlagProvider(
            configStore = get(),
            logger = get(),
        )
    }
    single<CatalogFeatureFlagProvider>(named(InjectQualifier.InMemory)) {
        get<RuntimeDebugOverrideFeatureFlagProvider>()
    }
}
