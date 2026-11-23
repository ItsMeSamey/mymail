package app.smallthings.email.compat.feature.account.server.settings.ui.incoming

import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.Effect
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.Event
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.State
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.ViewModel
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel

class FakeIncomingServerSettingsViewModel(
    override val mode: InteractionMode = InteractionMode.Create,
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
