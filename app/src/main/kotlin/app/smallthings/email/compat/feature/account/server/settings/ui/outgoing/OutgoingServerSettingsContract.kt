package app.smallthings.email.compat.feature.account.server.settings.ui.outgoing

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.compat.feature.account.server.settings.ui.common.ServerSettingsLoadState
import app.smallthings.email.compat.feature.account.common.ui.WithInteractionMode
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormValidation
import app.smallthings.email.core.validation.input.NumberInputField
import app.smallthings.email.core.validation.input.StringInputField
import app.smallthings.email.legacy.mail.ConnectionSecurity

interface OutgoingServerSettingsContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>, WithInteractionMode

    data class State(
        val server: StringInputField = StringInputField(),
        val security: ConnectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
        val port: NumberInputField = NumberInputField(ServerProtocol.Smtp.defaultPort(ConnectionSecurity.SSL_TLS_REQUIRED)),
        val authenticationType: AuthType = AuthType.PLAIN,
        val username: StringInputField = StringInputField(),
        val password: StringInputField = StringInputField(),
        val clientCertificateAlias: String? = null,
        val originalUsername: String? = null,
        val supportsOAuth2: Boolean = true,
        val loadState: ServerSettingsLoadState = ServerSettingsLoadState.Ready,
    ) {
        val availableAuthenticationTypes: List<AuthType>
            get() = listOfNotNull(
                AuthType.NONE, AuthType.PLAIN, AuthType.CRAM_MD5, AuthType.EXTERNAL,
                AuthType.XOAUTH2.takeIf { supportsOAuth2 },
            )
    }

    sealed interface Event {
        data class ServerChanged(val server: String) : Event
        data class SecurityChanged(val security: ConnectionSecurity) : Event
        data class PortChanged(val port: Long?) : Event
        data class AuthenticationTypeChanged(val authenticationType: AuthType) : Event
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

    fun interface Validator {
        fun validate(state: State): ServerFormValidation
    }
}
