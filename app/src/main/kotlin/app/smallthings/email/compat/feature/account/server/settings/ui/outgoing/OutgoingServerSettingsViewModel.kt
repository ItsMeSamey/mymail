package app.smallthings.email.compat.feature.account.server.settings.ui.outgoing

import app.smallthings.email.compat.feature.account.server.settings.ui.common.ServerSettingsLoadState
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.ConnectionSecurity
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.common.domain.entity.toSmtpDefaultPort
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.Effect
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.Event
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.State
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.Validator
import app.smallthings.email.compat.feature.account.server.settings.ui.outgoing.OutgoingServerSettingsContract.ViewModel
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.core.validation.ValidationSuccess

open class OutgoingServerSettingsViewModel(
    initialState: State = State(),
    override val mode: InteractionMode,
    private val validator: Validator,
    private val accountStateRepository: AccountDomainContract.AccountStateRepository,
) : BaseViewModel<State, Event, Effect>(initialState = initialState, durableEffects = true), ViewModel {

    override fun event(event: Event) {
        when (event) {
            Event.RetryLoadAccountState -> if (state.value.loadState == ServerSettingsLoadState.Failed) loadAccountState()
            Event.LoadAccountState -> handleOneTimeEvent(event, ::loadAccountState)

            is Event.ServerChanged -> updateState { it.copy(server = it.server.updateValue(event.server)) }

            is Event.SecurityChanged -> updateSecurity(event.security)

            is Event.PortChanged -> updateState { it.copy(port = it.port.updateValue(event.port)) }

            is Event.AuthenticationTypeChanged -> updateState {
                if (event.authenticationType in it.availableAuthenticationTypes) {
                    it.copy(authenticationType = event.authenticationType)
                } else {
                    it
                }
            }

            is Event.UsernameChanged -> updateState { state ->
                state.copy(
                    username = state.username.updateValue(event.username),
                    originalUsername = state.originalUsername?.takeIf { event.username == state.username.value },
                )
            }

            is Event.PasswordChanged -> updateState { it.copy(password = it.password.updateValue(event.password)) }

            is Event.ClientCertificateChanged -> updateState {
                it.copy(clientCertificateAlias = event.clientCertificateAlias)
            }

            Event.OnNextClicked -> if (state.value.loadState == ServerSettingsLoadState.Ready) onNext()

            Event.OnBackClicked -> onBack()
        }
    }

    protected open fun loadAccountState() {
        updateState {
            accountStateRepository.getState().toOutgoingServerSettingsState()
        }
    }

    private fun onNext() {
        submitConfig()
    }

    private fun updateSecurity(security: ConnectionSecurity) {
        updateState {
            it.copy(
                security = security,
                port = it.port.updateValue(security.toSmtpDefaultPort()),
            )
        }
    }

    private fun submitConfig() = with(state.value) {
        val serverResult = validator.validateServer(server.value)
        val portResult = validator.validatePort(port.value)
        val usernameResult = if (authenticationType.isUsernameRequired) {
            validator.validateUsername(username.value)
        } else {
            ValidationSuccess
        }
        val passwordResult = if (authenticationType.isPasswordRequired) {
            validator.validatePassword(password.value)
        } else {
            ValidationSuccess
        }

        val hasError = listOf(serverResult, portResult, usernameResult, passwordResult)
            .any { it is Outcome.Failure }

        updateState {
            it.copy(
                server = it.server.updateFromValidationOutcome(serverResult),
                port = it.port.updateFromValidationOutcome(portResult),
                username = it.username.updateFromValidationOutcome(usernameResult),
                password = it.password.updateFromValidationOutcome(passwordResult),
            )
        }

        if (!hasError) {
            accountStateRepository.setOutgoingServerSettings(state.value.toServerSettings())
            navigateNext()
        }
    }

    private fun onBack() {
        navigateBack()
    }

    private fun navigateBack() = emitEffect(Effect.NavigateBack)

    private fun navigateNext() = emitEffect(Effect.NavigateNext)
}
