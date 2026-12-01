package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import android.app.Activity
import android.content.Intent
import app.smallthings.email.compat.autodiscovery.api.AuthenticationType
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.autodiscovery.api.SmtpServerSettings
import app.smallthings.email.compat.feature.account.common.data.InMemoryAccountStateRepository
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationIntentResult
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationResult
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthContract as OAuth
import app.smallthings.email.compat.feature.account.oauth.ui.AccountOAuthViewModel
import app.smallthings.email.compat.feature.account.setup.domain.entity.AutoDiscoverySettingsFixture
import app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.AccountAutoDiscoveryContract.Event
import app.smallthings.email.core.common.net.toHostname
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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AccountAutoDiscoveryGoogleEntryTest {
    private val main = MainDispatcherHelper(UnconfinedTestDispatcher())
    @BeforeTest fun setUp() = main.setUp()
    @AfterTest fun tearDown() = main.tearDown()

    @Test fun `Next discovers a hosted Google domain and only explicit OAuth sign in launches once across owner replacement`() = runTest {
        val fixture = fixture()
        fixture.setup.event(Event.EmailAddressChanged("person@company.example"))
        fixture.setup.event(Event.OnNextClicked)
        runCurrent()
        assertThat(fixture.setup.state.value.configStep).isEqualTo(AccountAutoDiscoveryContract.ConfigStep.OAUTH)
        assertThat(fixture.oauth.state.value.isGoogleSignIn).isEqualTo(true)
        assertThat(fixture.requests).isEqualTo(emptyList<String>())
        fixture.oauth.event(OAuth.Event.SignInClicked)
        runCurrent()
        assertThat(fixture.requests).isEqualTo(listOf("imap.gmail.com:person@company.example"))
        val delivered = mutableListOf<OAuth.Effect>()
        val firstOwner = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fixture.oauth.collectEffects { delivered += it }
        }
        runCurrent()
        firstOwner.cancelAndJoin()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fixture.oauth.collectEffects { delivered += it }
        }
        runCurrent()
        assertThat(delivered.filterIsInstance<OAuth.Effect.LaunchOAuth>().size).isEqualTo(1)
        assertThat(fixture.repository.getState().authorizationState).isEqualTo(null)
    }

    @Test fun `Next leaves other providers and untrusted Google configurations awaiting authorization`() = runTest {
        for (configuration in listOf(settings(google = false), settings(trusted = false))) {
            val fixture = fixture { configuration }
            fixture.setup.event(Event.EmailAddressChanged("person@company.example"))
            fixture.setup.event(Event.OnNextClicked)
            runCurrent()
            assertThat(fixture.requests).isEqualTo(emptyList<String>())
            assertThat(fixture.repository.getState().authorizationState).isEqualTo(null)
        }
    }

    @Test fun `edited email supersedes Google discovery even if discovery ignores cancellation`() = runTest {
        lateinit var pending: Continuation<AutoDiscoveryResult>
        val fixture = fixture { email ->
            if (email == "old@company.example") suspendCoroutine { pending = it } else settings()
        }
        fixture.setup.event(Event.EmailAddressChanged("old@company.example"))
        fixture.setup.event(Event.OnNextClicked)
        runCurrent()
        fixture.setup.event(Event.EmailAddressChanged("new@company.example"))
        fixture.setup.event(Event.OnNextClicked)
        pending.resume(settings())
        runCurrent()
        assertThat(fixture.requests).isEqualTo(emptyList<String>())
        assertThat(fixture.oauth.state.value.emailAddress).isEqualTo("new@company.example")
    }

    @Test fun `Back invalidates queued Google launch without replay on new setup`() = runTest {
        val fixture = fixture()
        fixture.setup.event(Event.EmailAddressChanged("person@company.example"))
        fixture.setup.event(Event.OnNextClicked)
        runCurrent()
        fixture.oauth.event(OAuth.Event.SignInClicked)
        runCurrent()
        fixture.setup.event(Event.OnBackClicked)
        fixture.setup.event(Event.OnNextClicked)
        runCurrent()
        val delivered = mutableListOf<OAuth.Effect>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fixture.oauth.collectEffects { delivered += it }
        }
        runCurrent()
        assertThat(delivered).isEqualTo(emptyList<OAuth.Effect>())
        assertThat(fixture.requests.size).isEqualTo(1)
    }

    @Test fun `browser cancellation remains terminal until user retries`() = runTest {
        val fixture = fixture()
        val delivered = mutableListOf<OAuth.Effect>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            fixture.oauth.collectEffects { delivered += it }
        }
        fixture.setup.event(Event.EmailAddressChanged("person@company.example"))
        fixture.setup.event(Event.OnNextClicked)
        runCurrent()
        fixture.oauth.event(OAuth.Event.SignInClicked)
        runCurrent()
        fixture.oauth.event(OAuth.Event.OnOAuthResult(Activity.RESULT_CANCELED, null, fixture.oauth.attemptId))
        runCurrent()
        assertThat(fixture.requests.size).isEqualTo(1)
        assertThat(fixture.oauth.state.value.error).isEqualTo(OAuth.Error.Canceled)
        fixture.oauth.event(OAuth.Event.OnRetryClicked)
        runCurrent()
        assertThat(fixture.requests.size).isEqualTo(2)
        assertThat(delivered.filterIsInstance<OAuth.Effect.LaunchOAuth>().size).isEqualTo(2)
        assertThat(fixture.repository.getState().authorizationState).isEqualTo(null)
    }

    private fun fixture(discover: suspend (String) -> AutoDiscoveryResult = { settings() }): Fixture {
        val requests = mutableListOf<String>()
        val repository = InMemoryAccountStateRepository()
        val oauth = AccountOAuthViewModel(
            getOAuthRequestIntent = { host, email ->
                requests += "$host:$email"
                AuthorizationIntentResult.Success(Intent("test.synthetic.google"))
            },
            finishOAuthSignIn = { AuthorizationResult.Canceled },
            checkIsGoogleSignIn = { it == "imap.gmail.com" },
            logger = TestLogger(),
        )
        val setup = AccountAutoDiscoveryViewModel(
            validator = FakeAccountAutoDiscoveryValidator(),
            getAutoDiscovery = { discover(it) },
            accountStateRepository = repository,
            oAuthViewModel = oauth,
        )
        return Fixture(setup, oauth, repository, requests)
    }

    private data class Fixture(
        val setup: AccountAutoDiscoveryViewModel,
        val oauth: AccountOAuthViewModel,
        val repository: InMemoryAccountStateRepository,
        val requests: List<String>,
    )

    private fun settings(google: Boolean = true, trusted: Boolean = true): AutoDiscoveryResult.Settings {
        val source = AutoDiscoverySettingsFixture.settings
        return source.copy(
            incomingServerSettings = (source.incomingServerSettings as ImapServerSettings).copy(
                hostname = (if (google) "imap.gmail.com" else "imap.example.test").toHostname(),
                authenticationTypes = listOf(AuthenticationType.OAuth2),
            ),
            outgoingServerSettings = (source.outgoingServerSettings as SmtpServerSettings).copy(
                authenticationTypes = listOf(AuthenticationType.OAuth2),
            ),
            isTrusted = trusted,
        )
    }
}
