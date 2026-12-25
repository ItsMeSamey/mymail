package app.smallthings.email.compat.feature.account.setup.ui.createaccount

import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract.AccountCreator.AccountCreatorResult
import app.smallthings.email.compat.feature.account.setup.domain.DomainContract.UseCase.CreateAccount
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountContract.State
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountContract.ViewModel
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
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

class FakeCreateAccountViewModel(
    initialState: State = State(),
) : BaseViewModel<State, Event, Effect>(initialState), ViewModel {

    val events = mutableListOf<Event>()

    override fun event(event: Event) {
        events.add(event)
    }

    fun effect(effect: Effect) {
        emitEffect(effect)
    }
}
