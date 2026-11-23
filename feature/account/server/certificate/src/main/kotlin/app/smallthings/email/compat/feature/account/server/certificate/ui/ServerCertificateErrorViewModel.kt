package app.smallthings.email.compat.feature.account.server.certificate.ui

import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.feature.account.server.certificate.domain.ServerCertificateDomainContract
import app.smallthings.email.compat.feature.account.server.certificate.domain.ServerCertificateDomainContract.UseCase
import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.ServerCertificateError
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.Effect
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.Event
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.State
import kotlinx.coroutines.launch
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel

class ServerCertificateErrorViewModel(
    private val certificateErrorRepository: ServerCertificateDomainContract.ServerCertificateErrorRepository,
    private val addServerCertificateException: UseCase.AddServerCertificateException,
    private val formatServerCertificateError: UseCase.FormatServerCertificateError,
    initialState: State = State(),
) : BaseViewModel<State, Event, Effect>(initialState, durableEffects = true), ServerCertificateErrorContract.ViewModel {
    private val serverCertificateError: ServerCertificateError? = certificateErrorRepository.getCertificateError()

    init {
        serverCertificateError?.let { serverCertificateError ->
            updateState {
                it.copy(
                    certificateError = formatServerCertificateError(serverCertificateError),
                )
            }
        }
    }

    override fun event(event: Event) {
        when (event) {
            Event.OnShowAdvancedClicked -> showAdvanced()
            Event.OnCertificateAcceptedClicked -> acceptCertificate()
            Event.OnBackClicked -> navigateBack()
        }
    }

    private fun showAdvanced() {
        updateState {
            it.copy(isShowServerCertificate = true)
        }
    }

    private fun acceptCertificate() {
        val certificateError = requireNotNull(serverCertificateError)

        viewModelScope.launch {
            addServerCertificateException.addCertificate(
                hostname = certificateError.hostname,
                port = certificateError.port,
                certificate = certificateError.certificateChain.first(),
            )

            certificateErrorRepository.clearCertificateError()
            navigateCertificateAccepted()
        }
    }

    private fun navigateBack() {
        emitEffect(Effect.NavigateBack)
    }

    private fun navigateCertificateAccepted() {
        emitEffect(Effect.NavigateCertificateAccepted)
    }
}
