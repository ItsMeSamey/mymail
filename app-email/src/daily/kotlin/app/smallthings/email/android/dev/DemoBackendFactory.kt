package app.smallthings.email.android.dev

import app.smallthings.email.compat.backend.demo.DemoBackend
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.feature.account.AccountId

class DemoBackendFactory(
    private val backendStorageFactory: BackendStorageFactory,
) : BackendFactory {
    override fun createBackend(accountId: AccountId): Backend {
        val backendStorage = backendStorageFactory.createBackendStorage(accountId)
        return DemoBackend(backendStorage)
    }
}
