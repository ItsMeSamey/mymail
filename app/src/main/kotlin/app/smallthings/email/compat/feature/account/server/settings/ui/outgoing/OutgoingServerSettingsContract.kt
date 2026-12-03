package app.smallthings.email.compat.feature.account.server.settings.ui.outgoing

import app.smallthings.email.compat.feature.account.server.settings.ui.common.ServerSettingsLoadState
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthenticationType
import app.smallthings.email.compat.feature.account.common.domain.entity.ConnectionSecurity
import app.smallthings.email.compat.feature.account.common.domain.entity.toSmtpDefaultPort
import app.smallthings.email.compat.feature.account.common.ui.WithInteractionMode
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.input.NumberInputField
import app.smallthings.email.core.validation.input.StringInputField

interface OutgoingServerSettingsContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>, WithInteractionMode

    data class State(
        val server: StringInputField = StringInputField(),
        val security: ConnectionSecurity = ConnectionSecurity.DEFAULT,
        val port: NumberInputField = NumberInputField(ConnectionSecurity.DEFAULT.toSmtpDefaultPort()),
        val authenticationType: AuthenticationType = AuthenticationType.PasswordCleartext,
        val username: StringInputField = StringInputField(),
        val password: StringInputField = StringInputField(),
        val clientCertificateAlias: String? = null,
        val originalUsername: String? = null,
        val supportsOAuth2: Boolean = true,
        val loadState: ServerSettingsLoadState = ServerSettingsLoadState.Ready,
    ) {
        val availableAuthenticationTypes: List<AuthenticationType>
            get() = AuthenticationType.outgoing().filter { supportsOAuth2 || it != AuthenticationType.OAuth2 }
    }

    sealed interface Event {
        data class ServerChanged(val server: String) : Event
        data class SecurityChanged(val security: ConnectionSecurity) : Event
        data class PortChanged(val port: Long?) : Event
        data class AuthenticationTypeChanged(val authenticationType: AuthenticationType) : Event
        data class UsernameChanged(val username: String) : Event
        data class PasswordChanged(val password: String) : Event
        data class ClientCertificateChanged(val clientCertificateAlias: String?) : Event

        data object RetryLoadAccountState : Event
        data object LoadAccountState : Event

        data object OnNextClicked : Event
        data object OnBackClicked : Event
    }

    sealed interface Effect {
        data object NavigateNext : Effect
        data object NavigateBack : Effect
    }

    interface Validator {
        fun validateServer(server: String): ValidationOutcome
        fun validatePort(port: Long?): ValidationOutcome
        fun validateUsername(username: String): ValidationOutcome
        fun validatePassword(password: String): ValidationOutcome
    }
}
