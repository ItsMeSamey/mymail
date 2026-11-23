package app.smallthings.email.app.common.feature.account.usecase

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountRepository
import app.smallthings.email.feature.account.usecase.DeleteAccount

class DefaultDeleteAccount(
    private val accountRepository: AccountRepository,
) : DeleteAccount {
    override suspend fun invoke(accountId: AccountId) {
        accountRepository.delete(accountId)
    }
}
