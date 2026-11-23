package app.smallthings.email.compat.feature.account.setup.ui.options.sync

import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.State
import app.smallthings.email.compat.feature.account.setup.ui.options.sync.SyncOptionsContract.ViewModel
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel

class FakeSyncOptionsViewModel(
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
