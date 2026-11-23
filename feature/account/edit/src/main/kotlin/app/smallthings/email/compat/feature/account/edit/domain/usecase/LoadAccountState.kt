package app.smallthings.email.compat.feature.account.edit.domain.usecase

import app.smallthings.email.compat.feature.account.common.AccountCommonExternalContract
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.edit.domain.AccountEditDomainContract
import app.smallthings.email.feature.account.AccountId

class LoadAccountState(
    private val accountStateLoader: AccountCommonExternalContract.AccountStateLoader,
    private val accountStateRepository: AccountDomainContract.AccountStateRepository,
) : AccountEditDomainContract.UseCase.LoadAccountState {
    override suspend fun execute(accountId: AccountId): AccountState {
        val accountState = accountStateLoader.loadAccountState(accountId)

        if (accountState != null) {
            accountStateRepository.setState(accountState)
        } else {
            error("Account state for $accountId not found")
        }

        return accountState
    }
}
