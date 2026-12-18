package app.smallthings.email.app.common.feature.account

import app.smallthings.email.app.common.account.data.DefaultLegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountRepository

internal class DefaultAccountRepository(
    private val accountManager: DefaultLegacyAccountManager,
) : AccountRepository {
    @Synchronized
    override fun delete(accountId: AccountId) {
        accountManager.delete(accountId)
    }
}
