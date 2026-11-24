package app.smallthings.email.compat.feature.account.edit.ui.server.settings.save

import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel

interface SaveServerSettingsContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect> {
        val isIncoming: Boolean
    }

    data class State(
        val error: Failure? = null,
        val isLoading: Boolean = true,
    )

    sealed interface Event {
        data object SaveServerSettings : Event
        data object OnBackClicked : Event
    }

    sealed interface Effect {
        data object NavigateNext : Effect
        data object NavigateBack : Effect
    }

    sealed interface Failure {
        data object MailboxChangeRequiresNewAccount : Failure

        data class SaveServerSettingsFailed(
            val message: String,
        ) : Failure
    }
}
