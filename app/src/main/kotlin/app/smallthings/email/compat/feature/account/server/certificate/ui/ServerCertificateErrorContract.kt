package app.smallthings.email.compat.feature.account.server.certificate.ui

import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.FormattedServerCertificateError
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel

interface ServerCertificateErrorContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>

    data class State(
        val isShowServerCertificate: Boolean = false,
        val certificateError: FormattedServerCertificateError? = null,
        val isSavingCertificate: Boolean = false,
        val hasCertificateSaveError: Boolean = false,
    )

    sealed interface Event {
        data object OnShowAdvancedClicked : Event
        data object OnCertificateAcceptedClicked : Event
        data object OnBackClicked : Event
    }

    sealed interface Effect {
        data object NavigateCertificateAccepted : Effect
        data object NavigateBack : Effect
    }
}
