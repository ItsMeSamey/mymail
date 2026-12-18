package app.smallthings.email.compat.feature.account.server.validation.ui

import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.feature.account.common.AccountCommonExternalContract
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract.ServerOperation
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.common.ui.WizardConstants
import app.smallthings.email.compat.feature.account.oauth.domain.AccountOAuthDomainContract
import app.smallthings.email.compat.feature.account.oauth.domain.entity.OAuthResult
import app.smallthings.email.compat.feature.account.oauth.domain.entity.isOAuth
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract
import app.smallthings.email.compat.feature.account.server.certificate.domain.ServerCertificateDomainContract
import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.ServerCertificateError
import app.smallthings.email.compat.feature.account.server.validation.domain.ServerValidationDomainContract
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.Effect
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.Error
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.Event
import app.smallthings.email.compat.feature.account.server.validation.ui.ServerValidationContract.State
import app.smallthings.email.core.common.mail.Protocols
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.server.ServerSettingsValidationResult
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.SEND_CLIENT_INFO
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdOauthClientId
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdOauthRedirectUri
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings.clientIdPresetKey
import java.io.IOException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel

@Suppress("TooManyFunctions")
abstract class BaseServerValidationViewModel(
    private val accountStateRepository: AccountDomainContract.AccountStateRepository,
    private val accountStateLoader: AccountCommonExternalContract.AccountStateLoader,
    private val validateServerSettings: ServerValidationDomainContract.UseCase.ValidateServerSettings,
    private val authorizationStateRepository: AccountOAuthDomainContract.AuthorizationStateRepository,
    private val certificateErrorRepository: ServerCertificateDomainContract.ServerCertificateErrorRepository,
    override val oAuthViewModel: AccountOAuthContract.ViewModel,
    override val isIncomingValidation: Boolean = true,
    initialState: State? = null,
    private val checkedIncomingEdit: AccountState? = null,
) : BaseViewModel<State, Event, Effect>(
    initialState = checkedIncomingEdit?.toServerValidationState(isIncomingValidation)
        ?: initialState ?: accountStateRepository.getState().toServerValidationState(isIncomingValidation),
    durableEffects = true,
),
    ServerValidationContract.ViewModel {
    private val pageAccount = accountStateRepository.getState()
    private val pageOperation = accountStateRepository.bindServerOperation(pageAccount)
    private var pendingAuthorization: ServerOperation? = null
    private var lastValidation: ServerOperation? = null
    private var pendingNextAdmission: Pair<Effect.NavigateNext, ServerOperation>? = null

    override suspend fun collectEffects(onEffect: (Effect) -> Unit) {
        super<BaseViewModel>.collectEffects consume@{ effect ->
            if (effect is Effect.NavigateNext) {
                val admission = pendingNextAdmission?.takeIf { it.first === effect } ?: return@consume
                pendingNextAdmission = null
                if (!rejectStaleIncomingEdit() && !rejectStaleValidation(admission.second)) onEffect(effect)
            } else {
                onEffect(effect)
            }
        }
    }

    override fun event(event: Event) {
        if (event != Event.OnBackClicked && rejectStaleIncomingEdit()) return
        when (event) {
            Event.LoadAccountStateAndValidate -> handleOneTimeEvent(event, ::loadAccountStateAndValidate)
            is Event.OnOAuthResult -> onOAuthResult(event.result)
            Event.ValidateServerSettings -> onValidateConfig()
            Event.OnNextClicked -> navigateNext()
            Event.OnBackClicked -> onBack()
            Event.OnRetryClicked -> onRetry()
            Event.OnCertificateAccepted -> onRetry()
        }
    }

    private fun loadAccountStateAndValidate() {
        pendingAuthorization = null
        lastValidation = null
        oAuthViewModel.invalidate()
        updateState {
            (checkedIncomingEdit ?: accountStateRepository.getState()).toServerValidationState(isIncomingValidation)
        }
        onValidateConfig()
    }

    private fun rejectStaleIncomingEdit(): Boolean {
        val checked = checkedIncomingEdit ?: return false
        val staged = accountStateRepository.getState()
        if (staged.id == checked.id && staged.emailAddress == checked.emailAddress &&
            staged.incomingServerSettings == checked.incomingServerSettings
        ) return false

        pendingAuthorization = null
        lastValidation = null
        oAuthViewModel.invalidate()
        updateState {
            it.copy(
                error = Error.UnknownError("Incoming settings changed. Review them before checking again."),
                needsAuthorization = false,
                isLoading = false,
                isSuccess = false,
            )
        }
        return true
    }

    private fun onValidateConfig() {
        if (rejectPop3OutgoingOAuth()) return
        if (state.value.isSuccess) {
            navigateNext()
        } else if (state.value.serverSettings.isOAuth()) {
            checkOAuthState()
        } else {
            validateServerSettings()
        }
    }

    private fun rejectPop3OutgoingOAuth(): Boolean {
        val unsupported = !isIncomingValidation && state.value.serverSettings.isOAuth() &&
            accountStateRepository.getState().incomingServerSettings?.type == Protocols.POP3
        if (unsupported) updateError(Error.Pop3OutgoingOAuthUnsupported)
        return unsupported
    }

    private fun checkOAuthState() {
        val operation = bindAuthorizationOperation(state.value.serverSettings) ?: return
        val authorizationState = try {
            operation.getAuthorizationState()?.let(::AuthorizationState)
        } catch (_: IOException) {
            reportSupersededValidation()
            return
        }
        if (authorizationState != null && authorizationStateRepository.isAuthorized(authorizationState)) {
            validateServerSettings(operation)
        } else if (operation.isCurrent()) {
            startOAuthSignIn(pageAccount, operation)
        } else {
            reportSupersededValidation()
        }
    }

    private fun bindAuthorizationOperation(settings: ServerSettings?): ServerOperation? {
        val configured = if (isIncomingValidation) {
            pageAccount.incomingServerSettings
        } else {
            pageAccount.outgoingServerSettings
        }
        val operation = pageOperation?.takeIf { configured == settings && it.isCurrent() }
        if (operation == null) reportSupersededValidation()
        return operation
    }

    private fun reportSupersededValidation() {
        pendingAuthorization = null
        lastValidation = null
        oAuthViewModel.invalidate()
        updateState {
            it.copy(
                needsAuthorization = false,
                isLoading = false,
                isSuccess = false,
                error = Error.UnknownError("Account settings changed. Review them before checking again."),
            )
        }
    }

    private fun startOAuthSignIn(staged: AccountState, operation: ServerOperation) {
        val serverSettings = state.value.serverSettings
        val hostname = serverSettings?.host
        val emailAddress = staged.emailAddress ?: state.value.emailAddress
        val profileSettings = checkedIncomingEdit?.incomingServerSettings ?: staged.incomingServerSettings ?: serverSettings

        if (hostname == null || emailAddress == null) {
            updateError(Error.UnknownError("Hostname or email address not set"))
            return
        } else {
            oAuthViewModel.initState(
                AccountOAuthContract.State(
                    hostname = hostname,
                    emailAddress = emailAddress,
                    perAccountPresetKey = profileSettings?.clientIdPresetKey ?: "",
                    customOauthClientId = profileSettings?.clientIdOauthClientId,
                    customOauthRedirectUri = profileSettings?.clientIdOauthRedirectUri,
                ),
            )
            pendingAuthorization = operation
            // Native state collectors may render synchronously and register the OAuth callback.
            // Publish the sign-in screen only after its stable account identity is initialized.
            updateState { state ->
                state.copy(
                    needsAuthorization = true,
                )
            }
        }
    }

    private fun onOAuthResult(result: OAuthResult) {
        if (!state.value.needsAuthorization || result.attemptId != oAuthViewModel.attemptId) return
        val operation = pendingAuthorization ?: return
        if (result is OAuthResult.Success) {
            pendingAuthorization = null
            if (!operation.commitAuthorizationState(result.authorizationState)) {
                reportSupersededValidation()
                return
            }
            updateState { it.copy(needsAuthorization = false) }
            validateServerSettings(operation)
        }
    }

    private fun validateServerSettings(admittedAuthorization: ServerOperation? = null) {
        val settings = checkedIncomingEdit?.incomingServerSettings ?: state.value.serverSettings
        if (settings == null) {
            updateError(Error.UnknownError("Server settings not set"))
            return
        }
        val serverSettings = settings.copy(extra = settings.extra.toMap())
        val operation = admittedAuthorization ?: if (serverSettings.isOAuth()) {
            bindAuthorizationOperation(serverSettings) ?: return
        } else {
            pageOperation ?: return reportSupersededValidation()
        }
        lastValidation = operation
        viewModelScope.launch {
            if (rejectStaleIncomingEdit() || rejectPop3OutgoingOAuth() || rejectStaleValidation(operation)) return@launch
            updateState {
                it.copy(isLoading = true)
            }

            // Apply mailbox privacy only to this transport probe. Keep the raw server setting
            // in state so editing and saving do not silently disable its independent preference.
            val validationSettings = if (serverSettings.type == "imap" && shouldHideClientIdentity()) {
                serverSettings.copy(extra = serverSettings.extra + (SEND_CLIENT_INFO to false.toString()))
            } else {
                serverSettings
            }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (rejectStaleIncomingEdit() || rejectStaleValidation(operation)) return@launch
            val authStorage = operation.takeIf { serverSettings.isOAuth() }
            val result = validateServerSettings.execute(validationSettings, authStorage)
            // A canceled screen must not publish a late result from a non-cooperative validator.
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (rejectStaleIncomingEdit() || rejectStaleValidation(operation)) return@launch
            when (result) {
                ServerSettingsValidationResult.Success -> updateSuccess()

                is ServerSettingsValidationResult.AuthenticationError -> updateError(
                    Error.AuthenticationError(result.serverMessage),
                )

                is ServerSettingsValidationResult.CertificateError -> updateError(
                    Error.CertificateError(result.certificateChain),
                )

                ServerSettingsValidationResult.ClientCertificateError.ClientCertificateExpired -> updateError(
                    Error.ClientCertificateExpired,
                )

                ServerSettingsValidationResult.ClientCertificateError.ClientCertificateRetrievalFailure -> updateError(
                    Error.ClientCertificateRetrievalFailure,
                )

                is ServerSettingsValidationResult.NetworkError -> updateError(
                    Error.NetworkError(result.exception),
                )

                is ServerSettingsValidationResult.ServerError -> updateError(
                    Error.ServerError(result.serverMessage),
                )

                is ServerSettingsValidationResult.MissingServerCapabilityError -> updateError(
                    Error.MissingServerCapabilityError(result.capabilityName),
                )

                is ServerSettingsValidationResult.UnknownError -> updateError(
                    Error.UnknownError(result.exception.message ?: "Unknown error"),
                )
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun shouldHideClientIdentity(): Boolean {
        val accountId = checkedIncomingEdit?.id ?: accountStateRepository.getState().id ?: return false
        return try {
            val currentAccount = accountStateLoader.loadAccountState(accountId)
            currentAccount?.takeIf { it.id == accountId }?.isHideUserAgent ?: true
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (_: Exception) {
            // A failed privacy lookup suppresses identification, not the connection check.
            true
        }
    }

    private fun updateSuccess() {
        updateState {
            it.copy(
                isLoading = false,
                isSuccess = true,
            )
        }

        viewModelScope.launch {
            delay(WizardConstants.CONTINUE_NEXT_DELAY)
            navigateNext()
        }
    }

    private fun updateError(error: Error) {
        if (error is Error.CertificateError) {
            val serverSettings = checkNotNull(state.value.serverSettings)

            certificateErrorRepository.setCertificateError(
                ServerCertificateError(
                    hostname = serverSettings.host,
                    port = serverSettings.port,
                    certificateChain = error.certificateChain,
                ),
            )
        }

        updateState {
            it.copy(
                error = error,
                isLoading = false,
                isSuccess = false,
            )
        }
    }

    private fun rejectStaleValidation(operation: ServerOperation?): Boolean {
        if (operation == null || operation.isCurrent()) return false
        reportSupersededValidation()
        return true
    }

    private fun onBack() {
        navigateBack()
    }

    private fun onRetry() {
        updateState {
            it.copy(
                error = null,
            )
        }
        onValidateConfig()
    }

    private fun navigateBack() {
        pendingNextAdmission = null
        pendingAuthorization = null
        lastValidation = null
        oAuthViewModel.invalidate()
        viewModelScope.coroutineContext.cancelChildren()
        emitEffect(Effect.NavigateBack)
    }

    private fun navigateNext() {
        if (pendingNextAdmission != null || rejectStaleIncomingEdit()) return
        val admitted = lastValidation ?: pageOperation ?: return reportSupersededValidation()
        if (rejectStaleValidation(admitted)) return
        val effect = Effect.NavigateNext()
        pendingNextAdmission = effect to admitted
        pendingAuthorization = null
        lastValidation = null
        oAuthViewModel.invalidate()
        viewModelScope.coroutineContext.cancelChildren()
        emitEffect(effect)
    }
}
