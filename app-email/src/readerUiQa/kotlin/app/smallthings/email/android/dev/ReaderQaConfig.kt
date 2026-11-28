package app.smallthings.email.android.dev

import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.compat.autodiscovery.api.AutoDiscovery
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.readerqa.ReaderQaBackend
import app.smallthings.email.readerqa.readerQaAccountId
import org.koin.core.module.Module
import org.koin.core.qualifier.named

fun Module.developmentModuleAdditions() {
    single<Map<String, BackendFactory>>(named("developmentBackends")) {
        mapOf("demo" to ReaderQaBackendFactory(get()))
    }
    single<List<AutoDiscovery>>(named("extraAutoDiscoveries")) { emptyList() }
}

private class ReaderQaBackendFactory(private val storageFactory: BackendStorageFactory) : BackendFactory {
    override fun createBackend(accountId: AccountId): Backend {
        check(accountId == readerQaAccountId)
        return ReaderQaBackend(storageFactory.createBackendStorage(accountId))
    }
}
