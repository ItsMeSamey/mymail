package app.smallthings.email.app.common.account.data

import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.LegacyAccountRepository
import app.smallthings.email.feature.account.AccountId

class DefaultLegacyAccountRepository(private val accountManager: LegacyAccountManager) : LegacyAccountRepository {
    override fun observeById(accountId: AccountId) = accountManager.observeById(accountId)

    override suspend fun update(
        accountId: AccountId,
        transform: (LegacyAccount) -> LegacyAccount,
    ): LegacyAccount? = accountManager.update(accountId, transform)
}
