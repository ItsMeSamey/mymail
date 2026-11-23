package app.smallthings.email.compat.feature.account.server.validation.ui.fake

import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract
import app.smallthings.email.compat.feature.account.oauth.ui.fake.FakeAccountOAuthViewModel
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.Effect
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.Event
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.State
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.ViewModel
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel

class FakeIncomingServerValidationViewModel(
    override val oAuthViewModel: AccountOAuthContract.ViewModel = FakeAccountOAuthViewModel(),
    override val isIncomingValidation: Boolean = true,
    initialState: State = State(),
) : BaseViewModel<State, Event, Effect>(initialState), ServerValidationContract.IncomingViewModel {

    val events = mutableListOf<Event>()

    override fun event(event: Event) {
        events.add(event)
    }

    fun effect(effect: Effect) {
        emitEffect(effect)
    }
}
