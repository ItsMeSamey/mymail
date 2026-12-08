package app.smallthings.email.compat.feature.account.setup.ui.options.sync

import app.smallthings.email.compat.feature.account.setup.domain.entity.EmailCheckFrequency
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel

interface SyncOptionsContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>

    data class State(
        val checkFrequency: EmailCheckFrequency = EmailCheckFrequency.DEFAULT,
        val showNotification: Boolean = true,
    )

    sealed interface Event {
        data class OnCheckFrequencyChanged(val checkFrequency: EmailCheckFrequency) : Event
        data class OnShowNotificationChanged(val showNotification: Boolean) : Event

        data object LoadAccountState : Event

        data object OnNextClicked : Event
        data object OnBackClicked : Event
    }

    sealed interface Effect {
        object NavigateNext : Effect
        object NavigateBack : Effect
    }
}
