package app.smallthings.email.compat.feature.account.oauth.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.lifecycle.viewModelScope
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.oauth.domain.AccountOAuthDomainContract.UseCase
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationIntentResult
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationResult
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.Effect
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.Error
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.Event
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.State
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.ViewModel
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.ui.contract.mvi.BaseViewModel

private const val TAG = "AccountOAuthViewModel"

class AccountOAuthViewModel(
    initialState: State = State(),
    private val getOAuthRequestIntent: UseCase.GetOAuthRequestIntent,
    private val finishOAuthSignIn: UseCase.FinishOAuthSignIn,
    private val checkIsGoogleSignIn: UseCase.CheckIsGoogleSignIn,
    private val logger: Logger,
) : BaseViewModel<State, Event, Effect>(initialState, durableEffects = true), ViewModel {

    override var attemptId: String = UUID.randomUUID().toString()
        private set
    private var exchangeJob: Job? = null
    private var resultReceived = false

    private fun nextAttempt() {
        attemptId = UUID.randomUUID().toString()
        exchangeJob?.cancel()
        exchangeJob = null
        resultReceived = false
    }

    override fun invalidate() {
        nextAttempt()
        updateState { it.copy(isLoading = false, error = null) }
    }

    override suspend fun collectEffects(onEffect: (Effect) -> Unit) {
        super<BaseViewModel>.collectEffects { effect ->
            if (effect.attemptId == attemptId) onEffect(effect)
        }
    }

    override fun initState(state: State) {
        nextAttempt()
        val isGoogleSignIn = checkIsGoogleSignIn.execute(state.hostname)

        updateState {
            state.copy(
                isGoogleSignIn = isGoogleSignIn,
            )
        }
    }

    override fun event(event: Event) {
        when (event) {
            is Event.OnOAuthResult -> onOAuthResult(event)
            is Event.OnBrowserUnavailable -> if (event.attemptId == attemptId && !resultReceived) {
                resultReceived = true
                updateErrorState(Error.BrowserNotAvailable)
            }
            Event.SignInClicked -> onSignIn()
            Event.OnBackClicked -> navigateBack()
            Event.OnRetryClicked -> onRetry()
        }
    }

    private fun onSignIn() {
        nextAttempt()
        updateState { it.copy(isLoading = false, error = null) }
        val result = try {
            getOAuthRequestIntent.execute(
                hostname = state.value.hostname,
                emailAddress = state.value.emailAddress,
                perAccountPresetKey = state.value.perAccountPresetKey,
                customOauthClientId = state.value.customOauthClientId,
                customOauthRedirectUri = state.value.customOauthRedirectUri,
            )
        } catch (e: ActivityNotFoundException) {
            logger.error(tag = TAG, throwable = e) { "Failed to launch custom tabs. Browser is not available." }
            AuthorizationIntentResult.BrowserNotAvailable
        }

        when (result) {
            AuthorizationIntentResult.NotSupported -> {
                updateState { state ->
                    state.copy(
                        error = Error.NotSupported,
                    )
                }
            }

            AuthorizationIntentResult.BrowserNotAvailable ->
                updateErrorState(Error.BrowserNotAvailable)

            is AuthorizationIntentResult.Success -> {
                emitEffect(Effect.LaunchOAuth(result.intent, attemptId))
            }
        }
    }

    private fun onRetry() {
        updateState { state ->
            state.copy(
                error = null,
            )
        }
        onSignIn()
    }

    private fun onOAuthResult(event: Event.OnOAuthResult) {
        if (event.attemptId != attemptId || resultReceived) return
        resultReceived = true
        if (event.resultCode == Activity.RESULT_OK && event.data != null) {
            finishSignIn(event.data)
        } else {
            updateErrorState(Error.Canceled)
        }
    }

    private fun finishSignIn(data: Intent) {
        updateState { state ->
            state.copy(
                isLoading = true,
            )
        }
        val capturedAttempt = attemptId
        exchangeJob = viewModelScope.launch {
            val result = finishOAuthSignIn.execute(data)
            currentCoroutineContext().ensureActive()
            if (capturedAttempt != attemptId) return@launch
            when (result) {
                AuthorizationResult.BrowserNotAvailable -> updateErrorState(Error.BrowserNotAvailable)

                AuthorizationResult.Canceled -> updateErrorState(Error.Canceled)

                is AuthorizationResult.Failure -> updateErrorState(Error.Unknown(result.error))

                is AuthorizationResult.Success -> {
                    updateState { state ->
                        state.copy(isLoading = false)
                    }
                    navigateNext(authorizationState = result.state)
                }
            }
        }
    }

    private fun updateErrorState(error: Error) = updateState { state ->
        state.copy(
            error = error,
            isLoading = false,
        )
    }

    private fun navigateBack() {
        invalidate()
        emitEffect(Effect.NavigateBack(attemptId))
    }

    private fun navigateNext(authorizationState: AuthorizationState) {
        emitEffect(Effect.NavigateNext(authorizationState, attemptId))
    }
}
