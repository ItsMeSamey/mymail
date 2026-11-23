package app.smallthings.email.compat.feature.account.oauth.ui

import android.app.Activity
import android.content.Intent
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationIntentResult
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationResult
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.Effect
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.Event
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract.State
import app.smallthings.email.core.testing.coroutines.MainDispatcherHelper
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AccountOAuthAttemptIsolationTest {
    private val main = MainDispatcherHelper(UnconfinedTestDispatcher())
    @BeforeTest fun setUp() = main.setUp()
    @AfterTest fun tearDown() = main.tearDown()

    @Test fun `late exchange cannot survive A to B to A reinitialization`() = runTest {
        lateinit var exchange: Continuation<AuthorizationResult>
        val model = model { suspendCoroutine { exchange = it } }
        val oldAttempt = model.attemptId
        model.event(Event.OnOAuthResult(Activity.RESULT_OK, Intent(), oldAttempt))
        runCurrent()

        model.initState(State(hostname = "mail.example", emailAddress = "b@example.test"))
        model.initState(State(hostname = "mail.example", emailAddress = "a@example.test"))
        val currentAttempt = model.attemptId
        exchange.resume(AuthorizationResult.Success(AuthorizationState("obsolete-token")))
        runCurrent()
        val delivered = mutableListOf<Effect>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { model.collectEffects { delivered += it } }
        runCurrent()

        assertThat(currentAttempt == oldAttempt).isEqualTo(false)
        assertThat(delivered).isEqualTo(emptyList<Effect>())
        assertThat(model.state.value.emailAddress).isEqualTo("a@example.test")
        assertThat(model.state.value.isLoading).isEqualTo(false)
        assertThat(model.state.value.error).isEqualTo(null)
    }

    @Test fun `late failure does not replace the new retry state`() = runTest {
        lateinit var exchange: Continuation<AuthorizationResult>
        val model = model { suspendCoroutine { exchange = it } }
        model.event(Event.OnOAuthResult(Activity.RESULT_OK, Intent(), model.attemptId))
        runCurrent()
        model.event(Event.OnRetryClicked)
        val retry = model.attemptId
        exchange.resume(AuthorizationResult.Failure(Exception("obsolete exchange")))
        runCurrent()

        assertThat(model.attemptId).isEqualTo(retry)
        assertThat(model.state.value.error).isEqualTo(null)
        assertThat(model.state.value.isLoading).isEqualTo(false)
    }

    @Test fun `queued old launch success and back are discarded by the next owner`() = runTest {
        val model = model { AuthorizationResult.Success(AuthorizationState("first-token")) }
        model.event(Event.SignInClicked)
        model.event(Event.OnOAuthResult(Activity.RESULT_OK, Intent(), model.attemptId))
        runCurrent()
        model.event(Event.OnBackClicked)
        model.initState(State(hostname = "mail.example", emailAddress = "b@example.test"))
        model.event(Event.SignInClicked)
        val current = model.attemptId
        val delivered = mutableListOf<Effect>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { model.collectEffects { delivered += it } }
        runCurrent()

        assertThat(delivered.size).isEqualTo(1)
        assertThat(delivered.single() is Effect.LaunchOAuth).isEqualTo(true)
        assertThat(delivered.single().attemptId).isEqualTo(current)
    }

    @Test fun `old browser success cancel and unavailable callbacks cannot touch a retry`() = runTest {
        var exchanges = 0
        val model = model {
            exchanges++
            AuthorizationResult.Success(AuthorizationState("current-token"))
        }
        model.event(Event.SignInClicked)
        val old = model.attemptId
        model.event(Event.OnRetryClicked)
        val current = model.attemptId
        model.event(Event.OnOAuthResult(Activity.RESULT_OK, Intent(), old))
        model.event(Event.OnOAuthResult(Activity.RESULT_CANCELED, null, old))
        model.event(Event.OnBrowserUnavailable(old))
        runCurrent()
        assertThat(exchanges).isEqualTo(0)
        assertThat(model.state.value.error).isEqualTo(null)

        model.event(Event.OnOAuthResult(Activity.RESULT_OK, Intent(), current))
        model.event(Event.OnOAuthResult(Activity.RESULT_OK, Intent(), current))
        runCurrent()
        assertThat(exchanges).isEqualTo(1)
        val delivered = mutableListOf<Effect>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { model.collectEffects { delivered += it } }
        runCurrent()
        assertThat(delivered.filterIsInstance<Effect.NavigateNext>().size).isEqualTo(1)
    }

    private fun model(finish: suspend (Intent) -> AuthorizationResult) = AccountOAuthViewModel(
        initialState = State(hostname = "mail.example", emailAddress = "a@example.test"),
        getOAuthRequestIntent = { _, _ -> AuthorizationIntentResult.Success(Intent("test.oauth.request")) },
        finishOAuthSignIn = { finish(it) },
        checkIsGoogleSignIn = { false },
        logger = TestLogger(),
    )
}
