package app.smallthings.email.compat.feature.account.oauth.ui

import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.Effect
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.Event
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.State
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.ViewModel
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel

class FakeAccountOAuthViewModel(
    initialState: State = State(),
) : BaseViewModel<State, Event, Effect>(initialState), ViewModel {

    val events = mutableListOf<Event>()

    override var attemptId: String = java.util.UUID.randomUUID().toString()
        private set

    override fun invalidate() { attemptId = java.util.UUID.randomUUID().toString() }

    override fun initState(state: State) {
        invalidate()
        updateState { state }
    }

    override fun event(event: Event) {
        events.add(event)
    }

    fun effect(effect: Effect) {
        emitEffect(effect)
    }
}
