package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import app.smallthings.email.compat.feature.account.oauth.domain.entity.OAuthResult
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel
import app.smallthings.email.core.validation.ValidationOutcome
import app.smallthings.email.core.validation.input.BooleanInputField
import app.smallthings.email.core.validation.input.StringInputField

interface AccountAutoDiscoveryContract {

    enum class ConfigStep {
        EMAIL_ADDRESS,
        OAUTH,
        PASSWORD,
        MANUAL_SETUP,
    }

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect> {
        val oAuthViewModel: AccountOAuthContract.ViewModel

        fun initState(state: State)
    }

    data class State(
        val configStep: ConfigStep = ConfigStep.EMAIL_ADDRESS,
        val emailAddress: StringInputField = StringInputField(),
        val password: StringInputField = StringInputField(),
        val autoDiscoverySettings: AutoDiscoveryResult.Settings? = null,
        val configurationApproved: BooleanInputField = BooleanInputField(),
        val authorizationState: AuthorizationState? = null,

        val isSuccess: Boolean = false,
        val error: Error? = null,
        val isLoading: Boolean = false,

        val isNextButtonVisible: Boolean = true,
    )

    sealed interface Event {
        data class EmailAddressChanged(val emailAddress: String) : Event
        data class PasswordChanged(val password: String) : Event
        data class ResultApprovalChanged(val confirmed: Boolean) : Event
        data class OnOAuthResult(val result: OAuthResult) : Event

        data object OnNextClicked : Event
        data object OnGoogleSignInClicked : Event
        data object OnBackClicked : Event
        data object OnRetryClicked : Event
        data object OnEditConfigurationClicked : Event
    }

    sealed class Effect {
        abstract val configurationGeneration: Long
        data class NavigateNext(
            val result: AutoDiscoveryUiResult,
            override val configurationGeneration: Long = 0,
        ) : Effect()

        data class NavigateBack(override val configurationGeneration: Long = 0) : Effect()
    }

    interface Validator {
        fun validateEmailAddress(emailAddress: String): ValidationOutcome
        fun validatePassword(password: String): ValidationOutcome
        fun validateConfigurationApproval(isApproved: Boolean?, isAutoDiscoveryTrusted: Boolean?): ValidationOutcome
    }

    sealed interface Error {
        data object NetworkError : Error
        data object UnknownError : Error
    }

    data class AutoDiscoveryUiResult(
        val isAutomaticConfig: Boolean,
        val incomingProtocolType: IncomingProtocolType?,
    )
}
