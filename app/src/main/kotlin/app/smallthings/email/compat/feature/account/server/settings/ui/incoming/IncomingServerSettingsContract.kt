package app.smallthings.email.compat.feature.account.server.settings.ui.incoming

import app.smallthings.email.compat.feature.account.server.settings.ui.common.ServerSettingsLoadState
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthenticationType
import app.smallthings.email.compat.feature.account.common.domain.entity.ConnectionSecurity
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.common.domain.entity.toDefaultPort
import app.smallthings.email.compat.feature.account.common.ui.WithInteractionMode
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.legacy.mail.store.imap.ClientIdPresets
import app.smallthings.email.core.validation.input.NumberInputField
import app.smallthings.email.core.validation.input.StringInputField

interface IncomingServerSettingsContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>, WithInteractionMode

    data class State(
        val protocolType: IncomingProtocolType = IncomingProtocolType.DEFAULT,
        val server: StringInputField = StringInputField(),
        val security: ConnectionSecurity = IncomingProtocolType.DEFAULT.defaultConnectionSecurity,
        val port: NumberInputField = NumberInputField(
            IncomingProtocolType.DEFAULT.toDefaultPort(IncomingProtocolType.DEFAULT.defaultConnectionSecurity),
        ),
        val authenticationType: AuthenticationType = AuthenticationType.PasswordCleartext,
        val username: StringInputField = StringInputField(),
        val password: StringInputField = StringInputField(),
        val clientCertificateAlias: String? = null,
        val imapAutodetectNamespaceEnabled: Boolean = true,
        val imapPrefix: StringInputField = StringInputField(),
        val imapUseCompression: Boolean = true,
        val imapSendClientInfo: Boolean = true,
        val imapClientIdPresetKey: String = ClientIdPresets.EMAIL_MOBILE.key,
        val imapClientIdCustomName: StringInputField = StringInputField(),
        val imapClientIdCustomVersion: StringInputField = StringInputField(),
        val imapClientIdOauthClientId: StringInputField = StringInputField(),
        val imapClientIdOauthRedirectUri: StringInputField = StringInputField(),
        val preserveAbsentImapPrefix: Boolean = false,
        val originalUsername: String? = null,
        val originalManualImapPrefix: String? = null,
        val loadState: ServerSettingsLoadState = ServerSettingsLoadState.Ready,
    )

    sealed interface Event {
        data class ProtocolTypeChanged(val protocolType: IncomingProtocolType) : Event
        data class ServerChanged(val server: String) : Event
        data class SecurityChanged(val security: ConnectionSecurity) : Event
        data class PortChanged(val port: Long?) : Event
        data class AuthenticationTypeChanged(val authenticationType: AuthenticationType) : Event
        data class UsernameChanged(val username: String) : Event
        data class PasswordChanged(val password: String) : Event
        data class ClientCertificateChanged(val clientCertificateAlias: String?) : Event
        data class ImapAutoDetectNamespaceChanged(val enabled: Boolean) : Event
        data class ImapPrefixChanged(val imapPrefix: String) : Event
        data class ImapUseCompressionChanged(val useCompression: Boolean) : Event
        data class ImapSendClientInfoChanged(val sendClientInfo: Boolean) : Event
        data class ImapClientIdPresetChanged(val presetKey: String) : Event
        data class ImapClientIdCustomNameChanged(val name: String) : Event
        data class ImapClientIdCustomVersionChanged(val version: String) : Event
        data class ImapClientIdOauthClientIdChanged(val clientId: String) : Event
        data class ImapClientIdOauthRedirectUriChanged(val redirectUri: String) : Event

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
        fun validateImapPrefix(imapPrefix: String): ValidationOutcome
    }
}
