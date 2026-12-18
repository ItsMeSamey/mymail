package app.smallthings.email.compat.feature.account.setup.ui.createaccount

import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract.AccountStateRepository
import app.smallthings.email.compat.feature.account.common.ui.WizardConstants
import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract.AccountCreator.AccountCreatorResult
import app.smallthings.email.compat.feature.account.setup.domain.DomainContract.UseCase.CreateAccount
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.createaccount.CreateAccountContract.State
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.feature.account.AccountId

class CreateAccountViewModel(
    private val createAccount: CreateAccount,
    private val accountStateRepository: AccountStateRepository,
    initialState: State = State(),
) : BaseViewModel<State, Event, Effect>(initialState, durableEffects = true),
    CreateAccountContract.ViewModel {

    override fun event(event: Event) {
        when (event) {
            Event.CreateAccount -> handleOneTimeEvent(event, ::createAccount)
            Event.OnBackClicked -> maybeNavigateBack()
        }
    }

    private fun createAccount() {
        val accountState = accountStateRepository.getState()

        viewModelScope.launch {
            when (val result = createAccount.execute(accountState)) {
                is AccountCreatorResult.Success -> showSuccess(result.accountId)
                is AccountCreatorResult.Error -> showError(result)
            }
        }
    }

    private fun showSuccess(accountId: AccountId) {
        updateState {
            it.copy(
                isLoading = false,
                error = null,
            )
        }

        viewModelScope.launch {
            delay(WizardConstants.CONTINUE_NEXT_DELAY)
            navigateNext(accountId)
        }
    }

    private fun showError(error: AccountCreatorResult.Error) {
        updateState {
            it.copy(
                isLoading = false,
                error = error,
            )
        }
    }

    private fun maybeNavigateBack() {
        if (!state.value.isLoading) {
            navigateBack()
        }
    }

    private fun navigateBack() {
        viewModelScope.coroutineContext.cancelChildren()
        emitEffect(Effect.NavigateBack)
    }

    private fun navigateNext(accountId: AccountId) {
        viewModelScope.coroutineContext.cancelChildren()
        emitEffect(Effect.NavigateNext(accountId))
    }
}
