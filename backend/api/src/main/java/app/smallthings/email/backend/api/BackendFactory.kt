package app.smallthings.email.backend.api

import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.feature.account.AccountId

interface BackendFactory {
    fun createBackend(accountId: AccountId): Backend
}
