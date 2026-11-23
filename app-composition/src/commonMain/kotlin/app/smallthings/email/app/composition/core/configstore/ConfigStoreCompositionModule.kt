package app.smallthings.email.app.composition.core.configstore

import app.smallthings.email.core.configstore.backend.ConfigBackendFactory
import app.smallthings.email.core.configstore.backend.ConfigBackendProvider
import app.smallthings.email.core.configstore.backend.DataStoreConfigBackendFactory
import app.smallthings.email.core.configstore.backend.DefaultConfigBackendProvider
import org.koin.dsl.module

internal val configStoreCompositionModule = module {
    single<ConfigBackendFactory> { DataStoreConfigBackendFactory(fileManager = get()) }
    single<ConfigBackendProvider> { DefaultConfigBackendProvider(backendFactory = get()) }
}
