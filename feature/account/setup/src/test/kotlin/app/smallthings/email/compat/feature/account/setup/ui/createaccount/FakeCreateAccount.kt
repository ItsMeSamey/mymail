package app.smallthings.email.compat.feature.account.setup.ui.createaccount

import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract.AccountCreator.AccountCreatorResult
import app.smallthings.email.compat.feature.account.setup.domain.DomainContract.UseCase.CreateAccount
import app.smallthings.email.feature.account.AccountIdFactory
import kotlinx.coroutines.CompletableDeferred

class FakeCreateAccount : CreateAccount {
    val recordedInvocations = mutableListOf<AccountState>()

    var result: AccountCreatorResult = AccountCreatorResult.Success(AccountIdFactory.create())
    var completion: CompletableDeferred<AccountCreatorResult>? = null

    override suspend fun execute(
        accountState: AccountState,
    ): AccountCreatorResult {
        recordedInvocations.add(accountState)

        return completion?.await() ?: result
    }
}
