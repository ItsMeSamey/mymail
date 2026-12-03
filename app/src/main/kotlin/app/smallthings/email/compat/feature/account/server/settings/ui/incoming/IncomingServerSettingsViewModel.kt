package app.smallthings.email.compat.feature.account.server.settings.ui.incoming

import app.smallthings.email.compat.feature.account.server.settings.ui.common.ServerSettingsLoadState
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdPresetKey
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdOauthClientId
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdOauthRedirectUri
import app.smallthings.email.compat.feature.account.common.domain.entity.ConnectionSecurity
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.common.domain.entity.InteractionMode
import app.smallthings.email.compat.feature.account.common.domain.entity.toDefaultPort
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.Effect
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.Event
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.State
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.Validator
import app.smallthings.email.compat.feature.account.server.settings.ui.incoming.IncomingServerSettingsContract.ViewModel
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.core.validation.ValidationSuccess

open class IncomingServerSettingsViewModel(
    initialState: State = State(),
    override val mode: InteractionMode,
    private val validator: Validator,
    private val accountStateRepository: AccountDomainContract.AccountStateRepository,
) : BaseViewModel<State, Event, Effect>(initialState = initialState, durableEffects = true), ViewModel {

    @Suppress("CyclomaticComplexMethod")
    override fun event(event: Event) {
        when (event) {
            Event.RetryLoadAccountState -> if (state.value.loadState == ServerSettingsLoadState.Failed) loadAccountState()
            Event.LoadAccountState -> handleOneTimeEvent(event, ::loadAccountState)

            is Event.ProtocolTypeChanged -> updateProtocolType(event.protocolType)

            is Event.ServerChanged -> updateState { it.copy(server = it.server.updateValue(event.server)) }

            is Event.SecurityChanged -> updateSecurity(event.security)

            is Event.PortChanged -> updateState { it.copy(port = it.port.updateValue(event.port)) }

            is Event.AuthenticationTypeChanged -> updateState { it.copy(authenticationType = event.authenticationType) }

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

            is Event.ImapAutoDetectNamespaceChanged -> updateState {
                it.copy(imapAutodetectNamespaceEnabled = event.enabled)
            }

            is Event.ImapPrefixChanged -> updateState { state ->
                state.copy(
                    imapPrefix = state.imapPrefix.updateValue(event.imapPrefix),
                    preserveAbsentImapPrefix = state.preserveAbsentImapPrefix && event.imapPrefix == state.imapPrefix.value,
                    originalManualImapPrefix = state.originalManualImapPrefix?.takeIf {
                        event.imapPrefix == state.imapPrefix.value
                    },
                )
            }

            is Event.ImapUseCompressionChanged -> updateState { it.copy(imapUseCompression = event.useCompression) }

            is Event.ImapSendClientInfoChanged -> updateState { it.copy(imapSendClientInfo = event.sendClientInfo) }

            is Event.ImapClientIdPresetChanged -> updateState { it.copy(imapClientIdPresetKey = event.presetKey) }

            is Event.ImapClientIdCustomNameChanged -> updateState {
                it.copy(imapClientIdCustomName = it.imapClientIdCustomName.updateValue(event.name))
            }

            is Event.ImapClientIdCustomVersionChanged -> updateState {
                it.copy(imapClientIdCustomVersion = it.imapClientIdCustomVersion.updateValue(event.version))
            }

            is Event.ImapClientIdOauthClientIdChanged -> updateState {
                it.copy(imapClientIdOauthClientId = it.imapClientIdOauthClientId.updateValue(event.clientId))
            }

            is Event.ImapClientIdOauthRedirectUriChanged -> updateState {
                it.copy(imapClientIdOauthRedirectUri = it.imapClientIdOauthRedirectUri.updateValue(event.redirectUri))
            }

            Event.OnNextClicked -> if (state.value.loadState == ServerSettingsLoadState.Ready) onNext()

            Event.OnBackClicked -> onBack()
        }
    }

    protected open fun loadAccountState() {
        updateState {
            accountStateRepository.getState().toIncomingServerSettingsState()
        }
    }

    private fun onNext() {
        submitConfig()
    }

    private fun updateProtocolType(protocolType: IncomingProtocolType) {
        updateState {
            val allowedAuthenticationTypesForNewProtocol = protocolType.allowedAuthenticationTypes
            val newAuthenticationType = if (it.authenticationType in allowedAuthenticationTypesForNewProtocol) {
                it.authenticationType
            } else {
                allowedAuthenticationTypesForNewProtocol.first()
            }

            it.copy(
                protocolType = protocolType,
                security = protocolType.defaultConnectionSecurity,
                port = it.port.updateValue(
                    protocolType.toDefaultPort(protocolType.defaultConnectionSecurity),
                ),
                authenticationType = newAuthenticationType,
            )
        }
    }

    private fun updateSecurity(security: ConnectionSecurity) {
        updateState {
            it.copy(
                security = security,
                port = it.port.updateValue(it.protocolType.toDefaultPort(security)),
            )
        }
    }

    private fun submitConfig() = with(state.value) {
        val serverResult = validator.validateServer(server.value)
        val portResult = validator.validatePort(port.value)
        val usernameResult = validator.validateUsername(username.value)
        val passwordResult = if (authenticationType.isPasswordRequired) {
            validator.validatePassword(password.value)
        } else {
            ValidationSuccess
        }
        val imapPrefixResult = if (originalManualImapPrefix != null && originalManualImapPrefix == imapPrefix.value) {
            ValidationSuccess
        } else {
            validator.validateImapPrefix(imapPrefix.value)
        }

        val hasError = listOf(serverResult, portResult, usernameResult, passwordResult, imapPrefixResult)
            .any { it is Outcome.Failure }

        updateState {
            it.copy(
                server = it.server.updateFromValidationOutcome(serverResult),
                port = it.port.updateFromValidationOutcome(portResult),
                username = it.username.updateFromValidationOutcome(usernameResult),
                password = it.password.updateFromValidationOutcome(passwordResult),
                imapPrefix = it.imapPrefix.updateFromValidationOutcome(imapPrefixResult),
            )
        }

        if (!hasError) {
            val settings = state.value.toServerSettings()
            val accountState = accountStateRepository.getState()
            val previous = accountState.incomingServerSettings
            val registrationChanged = previous?.clientIdPresetKey != settings.clientIdPresetKey ||
                previous?.clientIdOauthClientId != settings.clientIdOauthClientId ||
                previous?.clientIdOauthRedirectUri != settings.clientIdOauthRedirectUri
            if (registrationChanged && accountState.authorizationState?.value != null) {
                // Clear only the draft authorization. The stored account stays usable until save.
                accountStateRepository.setAuthorizationState(
                    app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState(null),
                )
            }
            accountStateRepository.setIncomingServerSettings(settings)
            navigateNext()
        }
    }

    private fun onBack() {
        navigateBack()
    }

    private fun navigateBack() = emitEffect(Effect.NavigateBack)

    private fun navigateNext() = emitEffect(Effect.NavigateNext)
}
