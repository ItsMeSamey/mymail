package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import android.app.Activity
import android.content.Intent
import app.smallthings.email.compat.autodiscovery.api.AuthenticationType
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.autodiscovery.api.SmtpServerSettings
import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationIntentResult
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationResult
import app.smallthings.email.compat.feature.account.oauth.domain.entity.OAuthResult
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthViewModel
import app.smallthings.email.compat.feature.account.setup.domain.entity.AutoDiscoverySettingsFixture
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Event
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Effect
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AccountAutoDiscoveryOAuthAttemptTest {
    private val main = MainDispatcherHelper(UnconfinedTestDispatcher())
    @BeforeTest fun setUp() = main.setUp()
    @AfterTest fun tearDown() = main.tearDown()

    @Test fun `A exchange cannot attach to B after B enters OAuth`() = runTest {
        assertLateExchangeRejected(listOf("b@example.test"))
    }

    @Test fun `returning to email A cannot revive its original attempt`() = runTest {
        assertLateExchangeRejected(listOf("b@example.test", "a@example.test"))
    }

    @Test fun `editing email invalidates exchange before new discovery starts`() = runTest {
        lateinit var exchange: Continuation<AuthorizationResult>
        val fixture = fixture { suspendCoroutine { exchange = it } }
        wire(fixture)
        fixture.enterOAuth("a@example.test")
        fixture.completeBrowser("old")
        runCurrent()
        fixture.setup.event(Event.EmailAddressChanged("b@example.test"))
        exchange.resume(AuthorizationResult.Success(AuthorizationState("old-token")))
        runCurrent()

        assertThat(fixture.setup.state.value.configStep).isEqualTo(AccountAutoDiscoveryContract.ConfigStep.EMAIL_ADDRESS)
        assertThat(fixture.repository.getState().authorizationState).isEqualTo(null)
        assertThat(fixture.setup.state.value.authorizationState).isEqualTo(null)
    }

    @Test fun `queued parent navigation cannot advance a later configuration`() = runTest {
        val fixture = fixture { AuthorizationResult.Success(AuthorizationState(it.action)) }
        wire(fixture)
        fixture.enterOAuth("a@example.test")
        fixture.completeBrowser("old-accepted")
        runCurrent()
        assertThat(fixture.repository.getState().authorizationState?.value).isEqualTo("old-accepted")

        fixture.enterOAuth("b@example.test")
        fixture.enterOAuth("a@example.test")
        val navigation = mutableListOf<Effect>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fixture.setup.collectEffects { navigation += it }
        }
        runCurrent()
        assertThat(navigation).isEqualTo(emptyList<Effect>())
        assertThat(fixture.repository.getState().authorizationState).isEqualTo(null)

        fixture.completeBrowser("current-accepted")
        runCurrent()
        assertThat(navigation.size).isEqualTo(1)
        assertThat(fixture.repository.getState().authorizationState?.value).isEqualTo("current-accepted")
    }

    @Test fun `delayed discovery cannot initialize OAuth using the edited email`() = runTest {
        lateinit var discovery: Continuation<AutoDiscoveryResult>
        val fixture = fixture(
            discovery = { email ->
                if (email == "a@example.test") suspendCoroutine { discovery = it } else settings(email)
            },
            finish = { AuthorizationResult.Success(AuthorizationState("unused")) },
        )
        fixture.enterOAuth("a@example.test")
        fixture.enterOAuth("b@example.test")
        val currentAttempt = fixture.oauth.attemptId
        discovery.resume(settings("a@example.test"))
        runCurrent()

        assertThat(fixture.setup.state.value.emailAddress.value).isEqualTo("b@example.test")
        assertThat(fixture.oauth.state.value.emailAddress).isEqualTo("b@example.test")
        assertThat(fixture.oauth.attemptId).isEqualTo(currentAttempt)
    }

    @Test fun `untrusted discovery rejects an exchange after approval is withdrawn and granted again`() = runTest {
        lateinit var exchange: Continuation<AuthorizationResult>
        val fixture = fixture(
            discovery = { settings(it).copy(isTrusted = false) },
            finish = { intent ->
                if (intent.action == "old") suspendCoroutine { exchange = it }
                else AuthorizationResult.Success(AuthorizationState("fresh"))
            },
        )
        wire(fixture)
        val navigation = mutableListOf<Effect>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fixture.setup.collectEffects { navigation += it }
        }
        fixture.enterOAuth("a@example.test")
        fixture.setup.event(Event.ResultApprovalChanged(true))
        val old = fixture.oauth.attemptId
        fixture.completeBrowser("old")
        runCurrent()
        fixture.setup.event(Event.ResultApprovalChanged(false))
        fixture.setup.event(Event.ResultApprovalChanged(true))
        exchange.resume(AuthorizationResult.Success(AuthorizationState("old")))
        fixture.setup.event(Event.OnOAuthResult(OAuthResult.Success(AuthorizationState("old"), old)))
        runCurrent()
        assertThat(navigation.size).isEqualTo(0)
        assertThat(fixture.repository.getState().authorizationState?.value).isEqualTo(null)

        fixture.completeBrowser("fresh")
        runCurrent()
        assertThat(navigation.size).isEqualTo(1)
        assertThat(fixture.repository.getState().authorizationState?.value).isEqualTo("fresh")
    }

    @Test fun `untrusted result waits for current consent before publishing authorization`() = runTest {
        val fixture = fixture(
            discovery = { settings(it).copy(isTrusted = false) },
            finish = { AuthorizationResult.Success(AuthorizationState("untrusted")) },
        )
        wire(fixture)
        fixture.enterOAuth("a@example.test")
        val success = Event.OnOAuthResult(OAuthResult.Success(AuthorizationState("untrusted"), fixture.oauth.attemptId))
        fixture.setup.event(success)
        assertThat(fixture.setup.state.value.authorizationState).isEqualTo(null)
        fixture.setup.event(Event.ResultApprovalChanged(true))
        fixture.setup.event(success)
        assertThat(fixture.repository.getState().authorizationState?.value).isEqualTo(null)
        fixture.setup.event(Event.ResultApprovalChanged(false))
        val navigation = mutableListOf<Effect>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fixture.setup.collectEffects { navigation += it }
        }
        runCurrent()
        assertThat(navigation.size).isEqualTo(0)
        assertThat(fixture.setup.state.value.authorizationState).isEqualTo(null)
        assertThat(fixture.repository.getState().authorizationState?.value).isEqualTo(null)
    }

    @Test fun `withdrawing approval after returning to discovery drops its published token`() = runTest {
        val fixture = fixture(
            discovery = { settings(it).copy(isTrusted = false) },
            finish = { AuthorizationResult.Success(AuthorizationState("accepted")) },
        )
        wire(fixture)
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { fixture.setup.collectEffects { } }
        fixture.enterOAuth("a@example.test")
        fixture.setup.event(Event.ResultApprovalChanged(true))
        fixture.completeBrowser("accepted")
        runCurrent()
        val validation = requireNotNull(fixture.repository.bindServerOperation(fixture.repository.getState()))
        assertThat(validation.updateAuthorizationStateIfUnchanged("accepted", "refreshed")).isEqualTo(true)

        fixture.setup.event(Event.ResultApprovalChanged(false))

        assertThat(validation.updateAuthorizationStateIfUnchanged("refreshed", "late")).isEqualTo(false)
        assertThat(fixture.repository.getState().authorizationState).isEqualTo(null)
        assertThat(fixture.setup.state.value.authorizationState).isEqualTo(null)
        fixture.setup.event(Event.OnEditConfigurationClicked)
        assertThat(fixture.repository.getState().authorizationState?.value).isEqualTo(null)
    }

    @Test fun `withdrawing old approval preserves another staged account`() = runTest {
        val fixture = fixture(
            discovery = { settings(it).copy(isTrusted = false) },
            finish = { AuthorizationResult.Success(AuthorizationState("accepted")) },
        )
        wire(fixture)
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { fixture.setup.collectEffects { } }
        fixture.enterOAuth("a@example.test")
        fixture.setup.event(Event.ResultApprovalChanged(true))
        fixture.completeBrowser("accepted")
        runCurrent()
        val replacement = fixture.repository.getState().copy(
            emailAddress = "b@example.test",
            authorizationState = AuthorizationState("other"),
        )
        fixture.repository.setState(replacement)

        fixture.setup.event(Event.ResultApprovalChanged(false))

        assertThat(fixture.repository.getState()).isEqualTo(replacement)
        assertThat(fixture.setup.state.value.authorizationState).isEqualTo(null)
    }

    @Test fun `rediscovery at the same address requires fresh approval`() = runTest {
        val fixture = fixture(
            discovery = { settings(it).copy(isTrusted = false) },
            finish = { AuthorizationResult.Success(AuthorizationState("unused")) },
        )
        fixture.enterOAuth("a@example.test")
        fixture.setup.event(Event.ResultApprovalChanged(true))
        fixture.setup.event(Event.OnBackClicked)
        fixture.setup.event(Event.OnNextClicked)
        fixture.setup.event(Event.OnOAuthResult(OAuthResult.Success(AuthorizationState("old"), fixture.oauth.attemptId)))
        assertThat(fixture.setup.state.value.configurationApproved.value).isEqualTo(null)
        assertThat(fixture.setup.state.value.authorizationState).isEqualTo(null)
    }

    private suspend fun TestScope.assertLateExchangeRejected(targets: List<String>) {
        lateinit var exchange: Continuation<AuthorizationResult>
        val fixture = fixture { intent ->
            if (intent.action == "old") suspendCoroutine { exchange = it }
            else AuthorizationResult.Success(AuthorizationState("current-token"))
        }
        wire(fixture)
        fixture.enterOAuth("a@example.test")
        val oldAttempt = fixture.oauth.attemptId
        fixture.completeBrowser("old")
        runCurrent()
        targets.forEach(fixture::enterOAuth)
        val currentAttempt = fixture.oauth.attemptId
        exchange.resume(AuthorizationResult.Success(AuthorizationState("old-token")))
        runCurrent()
        // Exercise the storage boundary even if a future renderer forwards an obsolete result.
        fixture.setup.event(Event.OnOAuthResult(OAuthResult.Success(AuthorizationState("old-token"), oldAttempt)))
        assertThat(currentAttempt == oldAttempt).isEqualTo(false)
        assertThat(fixture.repository.getState().authorizationState).isEqualTo(null)
        assertThat(fixture.setup.state.value.authorizationState).isEqualTo(null)

        fixture.completeBrowser("current")
        runCurrent()
        assertThat(fixture.repository.getState().emailAddress).isEqualTo(targets.last())
        assertThat(fixture.repository.getState().authorizationState?.value).isEqualTo("current-token")
    }

    private fun TestScope.wire(fixture: Fixture) {
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fixture.oauth.collectEffects { effect ->
                when (effect) {
                    is AccountOAuthContract.Effect.NavigateNext -> fixture.setup.event(
                        Event.OnOAuthResult(OAuthResult.Success(effect.state, effect.attemptId)),
                    )
                    is AccountOAuthContract.Effect.NavigateBack -> fixture.setup.event(
                        Event.OnOAuthResult(OAuthResult.Failure(effect.attemptId)),
                    )
                    is AccountOAuthContract.Effect.LaunchOAuth -> Unit
                }
            }
        }
    }

    private fun fixture(
        discovery: suspend (String) -> AutoDiscoveryResult = { settings(it) },
        finish: suspend (Intent) -> AuthorizationResult,
    ): Fixture {
        val repository = InMemoryAccountStateRepository()
        val oauth = AccountOAuthViewModel(
            getOAuthRequestIntent = { _, _ -> AuthorizationIntentResult.Success(Intent("test.oauth")) },
            finishOAuthSignIn = { finish(it) },
            checkIsGoogleSignIn = { false },
            logger = TestLogger(),
        )
        val setup = AccountAutoDiscoveryViewModel(
            validator = FakeAccountAutoDiscoveryValidator(),
            getAutoDiscovery = { discovery(it) },
            accountStateRepository = repository,
            oAuthViewModel = oauth,
        )
        return Fixture(repository, oauth, setup)
    }

    private data class Fixture(
        val repository: InMemoryAccountStateRepository,
        val oauth: AccountOAuthViewModel,
        val setup: AccountAutoDiscoveryViewModel,
    ) {
        fun enterOAuth(email: String) {
            setup.event(Event.EmailAddressChanged(email))
            setup.event(Event.OnNextClicked)
        }
        fun completeBrowser(action: String) {
            oauth.event(AccountOAuthContract.Event.OnOAuthResult(Activity.RESULT_OK, Intent(action), oauth.attemptId))
        }
    }

    private fun settings(email: String): AutoDiscoveryResult.Settings {
        val source = AutoDiscoverySettingsFixture.settings
        return source.copy(
            incomingServerSettings = (source.incomingServerSettings as ImapServerSettings).copy(
                username = email, authenticationTypes = listOf(AuthenticationType.OAuth2),
            ),
            outgoingServerSettings = (source.outgoingServerSettings as SmtpServerSettings).copy(
                username = email, authenticationTypes = listOf(AuthenticationType.OAuth2),
            ),
        )
    }
}
