package app.smallthings.email.core.featureflag.inject

import app.smallthings.email.core.configstore.ConfigId
import app.smallthings.email.core.featureflag.data.configstore.DefaultFeatureFlagConfigStore
import app.smallthings.email.core.featureflag.data.configstore.FeatureFlagConfigStore
import org.koin.dsl.module

/** Persistent configuration is loaded only by builds with runtime flag overrides. */
val featureFlagStorageModule = module {
    single<FeatureFlagConfigStore> {
        DefaultFeatureFlagConfigStore(
            id = ConfigId(backend = "feature_flag", feature = "storage"),
            provider = get(),
        )
    }
}
