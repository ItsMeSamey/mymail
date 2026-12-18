package app.smallthings.email.app.common.core.configstore

import app.smallthings.email.core.configstore.backend.AndroidConfigBackendFileManager
import app.smallthings.email.core.configstore.backend.ConfigBackendFactory
import app.smallthings.email.core.configstore.backend.ConfigBackendFileManager
import app.smallthings.email.core.configstore.backend.ConfigBackendProvider
import app.smallthings.email.core.configstore.backend.DataStoreConfigBackendFactory
import app.smallthings.email.core.configstore.backend.DefaultConfigBackendProvider
import app.smallthings.email.core.featureflag.inject.featureFlagStorageModule
import org.koin.android.ext.koin.androidApplication
import org.koin.dsl.module

/** Included explicitly by debug and daily builds; release does not open this store. */
val appCommonConfigStoreModule = module {
    includes(featureFlagStorageModule)

    single<ConfigBackendFileManager> {
        AndroidConfigBackendFileManager(
            context = androidApplication(),
        )
    }
    single<ConfigBackendFactory> { DataStoreConfigBackendFactory(fileManager = get()) }
    single<ConfigBackendProvider> { DefaultConfigBackendProvider(backendFactory = get()) }
}
