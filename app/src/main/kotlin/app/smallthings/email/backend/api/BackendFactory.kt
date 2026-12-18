package app.smallthings.email.backend.api

import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.core.android.account.LegacyAccount

interface BackendFactory {
    fun createBackend(accountId: AccountId): Backend
    fun createBackend(account: LegacyAccount): Backend = createBackend(account.id)
}
