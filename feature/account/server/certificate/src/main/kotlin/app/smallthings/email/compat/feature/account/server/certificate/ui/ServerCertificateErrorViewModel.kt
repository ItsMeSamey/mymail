package app.smallthings.email.compat.feature.account.server.certificate.ui

import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.feature.account.server.certificate.domain.ServerCertificateDomainContract
import app.smallthings.email.compat.feature.account.server.certificate.domain.ServerCertificateDomainContract.UseCase
import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.ServerCertificateError
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.Effect
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.Event
import app.smallthings.email.compat.feature.account.server.certificate.ui.ServerCertificateErrorContract.State
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel

class ServerCertificateErrorViewModel(
    private val certificateErrorRepository: ServerCertificateDomainContract.ServerCertificateErrorRepository,
    private val addServerCertificateException: UseCase.AddServerCertificateException,
    private val formatServerCertificateError: UseCase.FormatServerCertificateError,
    initialState: State = State(),
    promptError: ServerCertificateError? = null,
) : BaseViewModel<State, Event, Effect>(initialState, durableEffects = true), ServerCertificateErrorContract.ViewModel {
    private val serverCertificateError = promptError ?: certificateErrorRepository.getCertificateError()
    private var acceptStarted = false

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
        val certificateError = serverCertificateError ?: return
        val certificate = certificateError.certificateChain.firstOrNull() ?: return
        if (acceptStarted) return
        acceptStarted = true

        viewModelScope.launch {
            addServerCertificateException.addCertificate(
                hostname = certificateError.hostname,
                port = certificateError.port,
                certificate = certificate,
            )

            if (certificateErrorRepository.getCertificateError() === certificateError) {
                certificateErrorRepository.clearCertificateError()
            }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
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
