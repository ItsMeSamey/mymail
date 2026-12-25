package app.smallthings.email.app.common.feature.account.usecase

import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountRepository
import app.smallthings.email.feature.account.usecase.DeleteAccount
import app.smallthings.email.feature.account.usecase.GetDefaultAccountId

class DefaultDeleteAccount(
    private val accountRepository: AccountRepository,
) : DeleteAccount {
    override suspend fun invoke(accountId: AccountId) {
        accountRepository.delete(accountId)
    }
}

class DefaultGetDefaultAccountId(
    private val accountManager: LegacyAccountManager,
) : GetDefaultAccountId {
    override operator fun invoke(): AccountId? {
        return accountManager.findAll().firstOrNull { it.isFinishedSetup }?.id
    }
}
