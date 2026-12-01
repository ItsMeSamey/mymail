package app.smallthings.email.compat.feature.account.server.validation.ui

import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract
import app.smallthings.email.compat.feature.account.oauth.ui.fake.FakeAccountOAuthViewModel
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.Effect
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.Event
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.State
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.ViewModel
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel

class FakeServerValidationViewModel(
    override val oAuthViewModel: AccountOAuthContract.ViewModel = FakeAccountOAuthViewModel(),
    override val isIncomingValidation: Boolean = true,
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
