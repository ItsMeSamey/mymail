package app.smallthings.email.backend.api

import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.feature.account.AccountId

interface BackendStorageFactory {
    fun createBackendStorage(accountId: AccountId): BackendStorage
}
