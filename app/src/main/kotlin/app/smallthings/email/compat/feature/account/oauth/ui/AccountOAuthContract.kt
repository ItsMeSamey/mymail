package app.smallthings.email.compat.feature.account.oauth.ui

import android.content.Intent
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.common.ui.WizardNavigationBarState
import app.smallthings.email.core.ui.contract.mvi.UnidirectionalViewModel

interface AccountOAuthContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect> {
        val attemptId: String
        fun invalidate()
        fun initState(state: State)
    }

    data class State(
        val hostname: String = "",
        val emailAddress: String = "",
        val wizardNavigationBarState: WizardNavigationBarState = WizardNavigationBarState(
            isNextEnabled = false,
        ),
        val isGoogleSignIn: Boolean = false,
        val error: Error? = null,
        val isLoading: Boolean = false,
        val perAccountPresetKey: String = "",
        val customOauthClientId: String? = null,
        val customOauthRedirectUri: String? = null,
    )

    sealed interface Event {
        data class OnOAuthResult(
            val resultCode: Int,
            val data: Intent?,
            val attemptId: String,
        ) : Event

        data class OnBrowserUnavailable(val attemptId: String) : Event
        object SignInClicked : Event
        object OnBackClicked : Event
        object OnRetryClicked : Event
    }

    sealed interface Effect {
        val attemptId: String
        data class LaunchOAuth(
            val intent: Intent,
            override val attemptId: String,
        ) : Effect

        data class NavigateNext(
            val state: AuthorizationState,
            override val attemptId: String,
        ) : Effect
        data class NavigateBack(override val attemptId: String) : Effect
    }

    sealed interface Error {
        object NotSupported : Error
        object Canceled : Error

        object BrowserNotAvailable : Error
        data class Unknown(val error: Exception) : Error
    }
}
