package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.autodiscovery.api.IncomingServerSettings
import app.smallthings.email.compat.autodiscovery.demo.DemoServerSettings
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.oauth.domain.entity.OAuthResult
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract
import app.smallthings.email.compat.feature.account.setup.domain.DomainContract.UseCase
import app.smallthings.email.compat.feature.account.setup.domain.entity.AutoDiscoveryAuthenticationType
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.AutoDiscoveryUiResult
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.ConfigStep
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Error
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.State
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Validator
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.core.validation.input.StringInputField

@Suppress("TooManyFunctions")
internal class AccountAutoDiscoveryViewModel(
    initialState: State = State(),
    private val validator: Validator,
    private val getAutoDiscovery: UseCase.GetAutoDiscovery,
    private val accountStateRepository: AccountDomainContract.AccountStateRepository,
    override val oAuthViewModel: AccountOAuthContract.ViewModel,
) : BaseViewModel<State, Event, Effect>(initialState, durableEffects = true), AccountAutoDiscoveryContract.ViewModel {

    internal var configurationGeneration = 0L
        private set
    private var discoveryJob: Job? = null
    private var pendingConsentOperation: AccountDomainContract.ServerOperation? = null
    private var publishedConsentOperation: AccountDomainContract.ServerOperation? = null

    private fun invalidateConfiguration(): Long {
        configurationGeneration++
        if (pendingConsentOperation != null || publishedConsentOperation != null) {
            publishedConsentOperation?.revokeAuthorizationForStage()
            publishedConsentOperation = null
            pendingConsentOperation = null
            updateState { it.copy(authorizationState = null) }
        }
        discoveryJob?.cancel()
        discoveryJob = null
        oAuthViewModel.invalidate()
        return configurationGeneration
    }

    override suspend fun collectEffects(onEffect: (Effect) -> Unit) {
        super<BaseViewModel>.collectEffects consume@{ effect ->
            if (effect.configurationGeneration != configurationGeneration) return@consume
            val operation = pendingConsentOperation
            if (operation != null) {
                pendingConsentOperation = null
                val current = state.value
                val authorization = current.authorizationState
                if (current.configurationApproved.value != true || authorization == null ||
                    !operation.commitAuthorizationState(authorization)
                ) {
                    updateState { it.copy(authorizationState = null) }
                    return@consume
                }
                publishedConsentOperation = operation
            }
            onEffect(effect)
        }
    }

    override fun initState(state: State) {
        invalidateConfiguration()
        updateState {
            state.copy()
        }
    }

    override fun event(event: Event) {
        when (event) {
            is Event.EmailAddressChanged -> changeEmailAddress(event.emailAddress)

            is Event.PasswordChanged -> changePassword(event.password)

            is Event.ResultApprovalChanged -> changeConfigurationApproval(event.confirmed)

            is Event.OnOAuthResult -> onOAuthResult(event.result)

            Event.OnNextClicked -> onNext()

            Event.OnGoogleSignInClicked -> {
                if (state.value.configStep == ConfigStep.EMAIL_ADDRESS && !state.value.isLoading) {
                    submitEmail(startGoogleSignIn = true)
                }
            }

            Event.OnBackClicked -> onBack()

            Event.OnRetryClicked -> onRetry()

            Event.OnEditConfigurationClicked -> {
                invalidateConfiguration()
                navigateNext(isAutomaticConfig = false)
            }
        }
    }

    private fun changeEmailAddress(emailAddress: String) {
        invalidateConfiguration()
        accountStateRepository.clear()
        updateState {
            State(
                emailAddress = StringInputField(value = emailAddress),
                isNextButtonVisible = true,
            )
        }
    }

    private fun changePassword(password: String) {
        updateState {
            it.copy(
                password = it.password.updateValue(password),
            )
        }
    }

    private fun changeConfigurationApproval(approved: Boolean) {
        if (!approved && state.value.configStep == ConfigStep.OAUTH && state.value.autoDiscoverySettings?.isTrusted == false) {
            invalidateConfiguration()
        }
        updateState {
            it.copy(
                configurationApproved = it.configurationApproved.updateValue(approved),
            )
        }
    }

    private fun onNext() {
        when (state.value.configStep) {
            ConfigStep.EMAIL_ADDRESS ->
                if (state.value.error != null) {
                    updateState {
                        it.copy(
                            error = null,
                            configStep = ConfigStep.PASSWORD,
                        )
                    }
                } else {
                    submitEmail()
                }

            ConfigStep.PASSWORD -> submitPassword()

            ConfigStep.OAUTH -> Unit

            ConfigStep.MANUAL_SETUP -> navigateNext(isAutomaticConfig = false)
        }
    }

    private fun onRetry() {
        updateState {
            it.copy(error = null)
        }
        loadAutoDiscovery()
    }

    private fun submitEmail(startGoogleSignIn: Boolean = false) {
        with(state.value) {
            val emailValidationResult = validator.validateEmailAddress(emailAddress.value)
            val hasError = emailValidationResult is Outcome.Failure

            updateState {
                it.copy(
                    emailAddress = it.emailAddress.updateFromValidationOutcome(emailValidationResult),
                )
            }

            if (!hasError) {
                loadAutoDiscovery(startGoogleSignIn)
            }
        }
    }

    private fun loadAutoDiscovery(startGoogleSignIn: Boolean = false) {
        val generation = invalidateConfiguration()
        val emailAddress = state.value.emailAddress.value
        discoveryJob = viewModelScope.launch {
            updateState {
                it.copy(
                    isLoading = true,
                )
            }

            val result = getAutoDiscovery.execute(emailAddress)
            currentCoroutineContext().ensureActive()
            if (generation != configurationGeneration) return@launch
            when (result) {
                AutoDiscoveryResult.NoUsableSettingsFound -> updateNoSettingsFound()
                is AutoDiscoveryResult.Settings -> updateAutoDiscoverySettings(result, startGoogleSignIn, generation)
                is AutoDiscoveryResult.NetworkError -> updateError(Error.NetworkError)
                is AutoDiscoveryResult.UnexpectedException -> updateError(Error.UnknownError)
            }
        }
    }

    private fun updateNoSettingsFound() {
        updateState {
            it.copy(
                isLoading = false,
                autoDiscoverySettings = null,
                configStep = ConfigStep.MANUAL_SETUP,
            )
        }
    }

    private fun updateAutoDiscoverySettings(
        settings: AutoDiscoveryResult.Settings,
        startGoogleSignIn: Boolean,
        generation: Long,
    ) {
        if (settings.incomingServerSettings is DemoServerSettings) {
            updateState {
                it.copy(
                    isLoading = false,
                    autoDiscoverySettings = settings,
                    configStep = ConfigStep.PASSWORD,
                    isNextButtonVisible = true,
                )
            }
            return
        }

        val imapServerSettings = settings.incomingServerSettings as ImapServerSettings
        val isOAuth = imapServerSettings.authenticationTypes.first() == AutoDiscoveryAuthenticationType.OAuth2

        if (isOAuth) {
            oAuthViewModel.initState(
                AccountOAuthContract.State(
                    hostname = imapServerSettings.hostname.value,
                    emailAddress = state.value.emailAddress.value,
                ),
            )
        }

        updateState {
            it.copy(
                isLoading = false,
                autoDiscoverySettings = settings,
                configStep = if (isOAuth) ConfigStep.OAUTH else ConfigStep.PASSWORD,
                isNextButtonVisible = !isOAuth,
            )
        }

        // This one-shot choice belongs to this discovery generation, not the rendered screen.
        // Google-hosted custom domains are identified by their discovered server, not their email suffix.
        if (startGoogleSignIn && generation == configurationGeneration && isOAuth && settings.isTrusted &&
            oAuthViewModel.state.value.isGoogleSignIn
        ) {
            oAuthViewModel.event(AccountOAuthContract.Event.SignInClicked)
        }
    }

    private fun updateError(error: Error) {
        updateState {
            it.copy(
                isLoading = false,
                error = error,
            )
        }
    }

    private fun submitPassword() {
        with(state.value) {
            val emailValidationResult = validator.validateEmailAddress(emailAddress.value)
            val passwordValidationResult = validator.validatePassword(password.value)
            val configurationApprovalValidationResult = validator.validateConfigurationApproval(
                isApproved = configurationApproved.value,
                isAutoDiscoveryTrusted = autoDiscoverySettings?.isTrusted,
            )
            val hasError = listOf(
                emailValidationResult,
                passwordValidationResult,
                configurationApprovalValidationResult,
            ).any { it is Outcome.Failure }

            updateState {
                it.copy(
                    emailAddress = it.emailAddress.updateFromValidationOutcome(emailValidationResult),
                    password = it.password.updateFromValidationOutcome(passwordValidationResult),
                    configurationApproved = it.configurationApproved.updateFromValidationOutcome(
                        configurationApprovalValidationResult,
                    ),
                )
            }

            if (!hasError) {
                navigateNext(state.value.autoDiscoverySettings != null)
            }
        }
    }

    private fun onBack() {
        invalidateConfiguration()
        when (state.value.configStep) {
            ConfigStep.EMAIL_ADDRESS -> {
                if (state.value.error != null) {
                    updateState {
                        it.copy(error = null)
                    }
                } else {
                    navigateBack()
                }
            }

            ConfigStep.OAUTH,
            ConfigStep.PASSWORD,
            ConfigStep.MANUAL_SETUP,
            -> updateState {
                State(emailAddress = it.emailAddress)
            }
        }
    }

    private fun onOAuthResult(result: OAuthResult) {
        if (state.value.configStep != ConfigStep.OAUTH || result.attemptId != oAuthViewModel.attemptId) return
        if (result is OAuthResult.Success) {
            val current = state.value
            val settings = current.autoDiscoverySettings ?: return
            if (!settings.isTrusted && current.configurationApproved.value != true) return
            updateState {
                it.copy(authorizationState = result.authorizationState)
            }

            navigateNext(isAutomaticConfig = true)
        } else {
            updateState {
                it.copy(authorizationState = null)
            }
        }
    }

    private fun navigateBack() = emitEffect(Effect.NavigateBack(configurationGeneration))

    private fun navigateNext(isAutomaticConfig: Boolean) {
        val current = state.value
        val account = current.toAccountState()
        if (isAutomaticConfig && current.configStep == ConfigStep.OAUTH && current.autoDiscoverySettings?.isTrusted == false) {
            // The user can withdraw approval while a completed browser result waits for the setup screen.
            val staged = account.copy(authorizationState = null)
            accountStateRepository.setState(staged)
            val operation = accountStateRepository.bindServerOperation(staged)
            if (operation == null) {
                updateState { it.copy(authorizationState = null) }
                return
            }
            pendingConsentOperation = operation
        } else {
            accountStateRepository.setState(account)
        }

        emitEffect(
            Effect.NavigateNext(
                configurationGeneration = configurationGeneration,
                result = mapToAutoDiscoveryResult(
                    isAutomaticConfig = isAutomaticConfig,
                    incomingServerSettings = state.value.autoDiscoverySettings?.incomingServerSettings,
                ),
            ),
        )
    }

    private fun mapToAutoDiscoveryResult(
        isAutomaticConfig: Boolean,
        incomingServerSettings: IncomingServerSettings?,
    ): AutoDiscoveryUiResult {
        val incomingProtocolType = if (incomingServerSettings is ImapServerSettings) {
            IncomingProtocolType.IMAP
        } else {
            null
        }

        return AutoDiscoveryUiResult(
            isAutomaticConfig = isAutomaticConfig,
            incomingProtocolType = incomingProtocolType,
        )
    }
}
