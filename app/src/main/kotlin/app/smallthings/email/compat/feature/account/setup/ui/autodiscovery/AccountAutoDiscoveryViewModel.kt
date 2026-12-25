package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import androidx.lifecycle.viewModelScope
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.autodiscovery.api.AuthenticationType
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.autodiscovery.api.IncomingServerSettings
import app.smallthings.email.compat.autodiscovery.demo.DemoServerSettings
import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.oauth.domain.entity.OAuthResult
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract
import app.smallthings.email.compat.feature.account.server.settings.domain.ServerFormNative
import app.smallthings.email.compat.feature.account.setup.domain.DomainContract.UseCase
import app.smallthings.email.compat.feature.account.setup.domain.usecase.ValidateConfigurationApproval
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.AutoDiscoveryUiResult
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.ConfigStep
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Effect
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Error
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.State
import app.smallthings.email.core.common.mail.MailboxNative
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel
import app.smallthings.email.core.validation.input.StringInputField
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import net.thunderbird.components.core.outcome.Outcome

@Suppress("TooManyFunctions")
internal class AccountAutoDiscoveryViewModel(
    initialState: State = State(),
    private val getAutoDiscovery: UseCase.GetAutoDiscovery,
    private val accountStateRepository: AccountDomainContract.AccountStateRepository,
    override val oAuthViewModel: AccountOAuthContract.ViewModel,
) : BaseViewModel<State, Event, Effect>(initialState, durableEffects = true), AccountAutoDiscoveryContract.ViewModel {

    internal var configurationGeneration = 0L
        private set
    private val configurationApprovalValidator = ValidateConfigurationApproval()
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
        if (!approved && AutoDiscoveryPolicy.plan(state.value).untrustedOAuth) {
            invalidateConfiguration()
        }
        updateState {
            it.copy(
                configurationApproved = it.configurationApproved.updateValue(approved),
            )
        }
    }

    private fun onNext() {
        when (AutoDiscoveryPolicy.plan(state.value).next) {
            AutoDiscoveryPolicy.Next.EMAIL -> submitEmail()
            AutoDiscoveryPolicy.Next.PASSWORD -> submitPassword()
            AutoDiscoveryPolicy.Next.MANUAL -> navigateNext(isAutomaticConfig = false)
            AutoDiscoveryPolicy.Next.NONE -> Unit
        }
    }

    private fun onRetry() {
        if (!AutoDiscoveryPolicy.plan(state.value).showError) return
        updateState {
            it.copy(error = null)
        }
        loadAutoDiscovery()
    }

    private fun submitEmail() {
        with(state.value) {
            val emailValidationResult = MailboxNative.validateAccount(emailAddress.value)
            val hasError = emailValidationResult is Outcome.Failure

            updateState {
                it.copy(
                    emailAddress = it.emailAddress.updateFromValidationOutcome(emailValidationResult),
                )
            }

            if (!hasError) {
                loadAutoDiscovery()
            }
        }
    }

    private fun loadAutoDiscovery() {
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
                is AutoDiscoveryResult.Settings -> updateAutoDiscoverySettings(result)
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

    private fun updateAutoDiscoverySettings(settings: AutoDiscoveryResult.Settings) {
        val imap = if (settings.incomingServerSettings is DemoServerSettings) null
            else settings.incomingServerSettings as ImapServerSettings
        val plan = AutoDiscoveryPolicy.result(imap?.authenticationTypes?.first() == AuthenticationType.OAuth2)
        if (plan.initializeOAuth) {
            oAuthViewModel.initState(
                AccountOAuthContract.State(
                    hostname = checkNotNull(imap).hostname.value,
                    emailAddress = state.value.emailAddress.value,
                ),
            )
        }
        updateState {
            it.copy(
                isLoading = false,
                autoDiscoverySettings = settings,
                configStep = plan.step,
                isNextButtonVisible = plan.showNext,
            )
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
            val emailValidationResult = MailboxNative.validateAccount(emailAddress.value)
            val passwordValidationResult = ServerFormNative.validatePassword(password.value)
            val configurationApprovalValidationResult = configurationApprovalValidator.execute(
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
        when (AutoDiscoveryPolicy.plan(state.value).back) {
            AutoDiscoveryPolicy.Back.EXIT -> navigateBack()
            AutoDiscoveryPolicy.Back.RESET_BUSY -> updateState { it.copy(isLoading = false, error = null) }
            AutoDiscoveryPolicy.Back.RESET_FORM -> updateState { State(emailAddress = it.emailAddress) }
            AutoDiscoveryPolicy.Back.NONE -> Unit
        }
    }

    private fun onOAuthResult(result: OAuthResult) {
        if (!AutoDiscoveryPolicy.plan(state.value).oauthStep || result.attemptId != oAuthViewModel.attemptId) return
        if (result is OAuthResult.Success) {
            if (!AutoDiscoveryPolicy.plan(state.value).acceptOAuthSuccess) return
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
        if (isAutomaticConfig && AutoDiscoveryPolicy.plan(current).untrustedOAuth) {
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

internal object AutoDiscoveryPolicy {
    private external fun loadV1(): IntArray
    private val rows = run {
        MailNativeLibrary.load()
        loadV1().also { check(it.size == 258) }
    }

    fun plan(state: State): Plan {
        val trust = state.autoDiscoverySettings?.isTrusted
        val flags = state.configStep.ordinal or
            (if (state.error != null) 4 else 0) or (if (state.isLoading) 8 else 0) or
            (if (trust != null) 16 else 0) or (if (trust == false) 32 else 0) or
            (if (state.configurationApproved.value == true) 64 else 0) or
            (if (state.isNextButtonVisible) 128 else 0)
        return Plan(rows[flags])
    }

    fun result(oauthFirst: Boolean) = Result(rows[if (oauthFirst) 257 else 256])

    @JvmInline
    value class Plan(private val wire: Int) {
        val showEmail get() = wire and 1 != 0
        val showError get() = wire and 2 != 0
        val showLoading get() = wire and 4 != 0
        val showPassword get() = wire and 8 != 0
        val showSummary get() = wire and 16 != 0
        val hasSettings get() = wire and 32 != 0
        val showUntrusted get() = wire and 64 != 0
        val showApproval get() = wire and 128 != 0
        val showOAuth get() = wire and 256 != 0
        val enableOAuth get() = wire and 512 != 0
        val showNext get() = wire and 1024 != 0
        val next get() = Next.entries[(wire ushr 11) and 3]
        val back get() = Back.entries[(wire ushr 13) and 3]
        val untrustedOAuth get() = wire and (1 shl 15) != 0
        val oauthStep get() = wire and (1 shl 16) != 0
        val acceptOAuthSuccess get() = wire and (1 shl 17) != 0
    }

    @JvmInline
    value class Result(private val wire: Int) {
        val step get() = ConfigStep.entries[wire and 3]
        val showNext get() = wire and 4 != 0
        val initializeOAuth get() = wire and 8 != 0
    }

    enum class Next { NONE, EMAIL, PASSWORD, MANUAL }
    enum class Back { NONE, EXIT, RESET_BUSY, RESET_FORM }
}
