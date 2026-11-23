package app.smallthings.email.compat.feature.account.setup.ui.createaccount

import app.smallthings.email.compat.feature.account.setup.AccountSetupExternalContract.AccountCreator.AccountCreatorResult.Error
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.feature.account.AccountId

interface CreateAccountContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>

    data class State(
        val isLoading: Boolean = true,
        val error: Error? = null,
    )

    sealed interface Event {
        data object CreateAccount : Event
        data object OnBackClicked : Event
    }

    sealed interface Effect {
        data class NavigateNext(val accountId: AccountId) : Effect
        data object NavigateBack : Effect
    }
}
