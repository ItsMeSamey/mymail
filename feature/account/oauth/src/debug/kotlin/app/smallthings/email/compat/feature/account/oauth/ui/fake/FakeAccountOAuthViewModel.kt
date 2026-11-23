package app.smallthings.email.compat.feature.account.oauth.ui.fake

import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.Effect
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.Event
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.State
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.ViewModel
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel

class FakeAccountOAuthViewModel : BaseViewModel<State, Event, Effect>(State()), ViewModel {
    override fun initState(state: State) = Unit
    override fun event(event: Event) = Unit
}
