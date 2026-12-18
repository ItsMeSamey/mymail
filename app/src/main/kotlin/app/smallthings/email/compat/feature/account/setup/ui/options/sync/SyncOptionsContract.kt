package app.smallthings.email.compat.feature.account.setup.ui.options.sync

import app.smallthings.email.compat.feature.account.common.domain.entity.AccountSyncOptions
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel

interface SyncOptionsContract {

    interface ViewModel : UnidirectionalViewModel<AccountSyncOptions, Event, Effect> {
        val intervals: List<Int>
    }

    sealed interface Event {
        data class OnCheckFrequencyChanged(val minutes: Int) : Event
        data class OnShowNotificationChanged(val showNotification: Boolean) : Event

        data object OnNextClicked : Event
        data object OnBackClicked : Event
    }

    sealed interface Effect {
        object NavigateNext : Effect
        object NavigateBack : Effect
    }
}
