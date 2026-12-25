package app.smallthings.email.compat.feature.account.oauth.domain.usecase

import android.content.Intent
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.oauth.domain.FakeAuthorizationRepository
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationIntentResult
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationResult
import app.smallthings.email.core.common.oauth.OAuthConfiguration
import app.smallthings.email.legacy.mail.store.imap.ClientIdPresets
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import kotlinx.coroutines.test.runTest
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner

class CheckIsGoogleSignInTest {

    private val testSubject = CheckIsGoogleSignIn()

    @Test
    fun `should return true when hostname ends with a google domain`() {
        val hostnames = listOf(
            "mail.gmail.com",
            "mail.googlemail.com",
            "mail.google.com",
        )

        for (hostname in hostnames) {
            assertThat(testSubject.execute(hostname)).isTrue()
        }
    }

    @Test
    fun `should return false when hostname does not end with a google domain`() {
        val hostnames = listOf(
            "mail.example.com",
            "mail.example.org",
            "mail.example.net",
        )

        for (hostname in hostnames) {
            assertThat(testSubject.execute(hostname)).isFalse()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
class FinishOAuthSignInTest {

    @Test
    fun `should return failure when intent has encoded exception`() = runTest {
        val intent = Intent()
        val exception = AuthorizationException(
            AuthorizationException.TYPE_GENERAL_ERROR,
            1,
            "error",
            "error_description",
            null,
            null,
        )
        val repository = FakeAuthorizationRepository(
            answerGetAuthorizationException = exception,
        )
        val testSubject = FinishOAuthSignIn(
            repository = repository,
        )

        val result = testSubject.execute(intent)

        assertThat(result).isEqualTo(AuthorizationResult.Failure(exception))
        assertThat(repository.recordedGetAuthorizationExceptionIntent).isEqualTo(intent)
    }

    @Test
    fun `should return canceled when intent has no response and no exception`() = runTest {
        val intent = Intent()
        val repository = FakeAuthorizationRepository(
            answerGetAuthorizationResponse = null,
            answerGetAuthorizationException = null,
        )
        val testSubject = FinishOAuthSignIn(
            repository = repository,
        )

        val result = testSubject.execute(intent)

        assertThat(result).isEqualTo(AuthorizationResult.Canceled)
        assertThat(repository.recordedGetAuthorizationResponseIntent).isEqualTo(intent)
        assertThat(repository.recordedGetAuthorizationExceptionIntent).isEqualTo(intent)
    }

    @Test
    fun `should return success when intent has response`() = runTest {
        val authorizationState = AuthorizationState()
        val intent = Intent()
        val response = mock<AuthorizationResponse>()
        val repository = FakeAuthorizationRepository(
            answerGetAuthorizationResponse = response,
            answerGetAuthorizationException = null,
            answerGetExchangeToken = AuthorizationResult.Success(authorizationState),
        )
        val testSubject = FinishOAuthSignIn(
            repository = repository,
        )

        val result = testSubject.execute(intent)

        assertThat(result).isEqualTo(AuthorizationResult.Success(authorizationState))
        assertThat(repository.recordedGetAuthorizationResponseIntent).isEqualTo(intent)
        assertThat(repository.recordedGetAuthorizationExceptionIntent).isEqualTo(intent)
        assertThat(repository.recordedGetExchangeTokenResponse).isEqualTo(response)
    }
}

class GetOAuthRequestIntentTest {

    @Test
    fun `should return NotSupported when hostname has no oauth configuration`() = runTest {
        val testSubject = GetOAuthRequestIntent(
            repository = FakeAuthorizationRepository(),
            configurationProvider = { null },
        )
        val hostname = "hostname"
        val emailAddress = "emailAddress"

        val result = testSubject.execute(hostname, emailAddress)

        assertThat(result).isEqualTo(AuthorizationIntentResult.NotSupported)
    }

    @Test
    fun `should return Success when repository has intent`() = runTest {
        val intent = Intent()
        val repository = FakeAuthorizationRepository(
            answerGetAuthorizationRequestIntent = AuthorizationIntentResult.Success(intent),
        )
        val testSubject = GetOAuthRequestIntent(
            repository = repository,
            configurationProvider = { oAuthConfiguration },
        )
        val hostname = "hostname"
        val emailAddress = "emailAddress"

        val result = testSubject.execute(hostname, emailAddress)

        assertThat(result).isEqualTo(
            AuthorizationIntentResult.Success(
                intent = intent,
            ),
        )
        assertThat(repository.recordedGetAuthorizationRequestIntentConfiguration).isEqualTo(oAuthConfiguration)
        assertThat(repository.recordedGetAuthorizationRequestIntentEmailAddress).isEqualTo(emailAddress)
    }

    private companion object {
        val oAuthConfiguration = OAuthConfiguration(
            clientId = "clientId",
            scopes = listOf("scope", "scope2"),
            authorizationEndpoint = "auth.example.com",
            tokenEndpoint = "token.example.com",
            redirectUri = "redirect.example.com",
        )
    }
}

class OAuthProfileResolverTest {
    private val mobile = OAuthConfiguration(
        clientId = "retained-mobile-registration",
        scopes = listOf("mail"),
        authorizationEndpoint = "https://accounts.google.com/o/oauth2/v2/auth",
        tokenEndpoint = "https://oauth2.googleapis.com/token",
        redirectUri = "net.thunderbird.android:/oauth2redirect",
        issuer = "accounts.google.com",
    )

    @Test fun mobileRegistrationIsUnchanged() {
        assertSame(mobile, OAuthProfileResolver.resolve(mobile, ClientIdPresets.EMAIL_MOBILE.key))
    }

    @Test fun desktopUsesDonorRegistrationWithoutChangingProviderEndpoints() {
        val result = requireNotNull(OAuthProfileResolver.resolve(mobile, ClientIdPresets.EMAIL_DESKTOP.key))
        assertEquals("406964657835-aq8lmia8j95dhl1a2bvharmfk3t1hgqj.apps.googleusercontent.com", result.clientId)
        assertEquals("http://localhost", result.redirectUri)
        assertEquals(mobile.authorizationEndpoint, result.authorizationEndpoint)
        assertEquals(mobile.tokenEndpoint, result.tokenEndpoint)
        assertEquals("retained-mobile-registration", mobile.clientId)
    }

    @Test fun desktopRegisteredCallbackPathsArePreserved() {
        val key = ClientIdPresets.EMAIL_DESKTOP.key
        assertEquals("http://127.0.0.1/fastmail",
            OAuthProfileResolver.resolve(mobile.copy(issuer = "www.fastmail.com"), key)?.redirectUri)
        assertEquals("net.thunderbird://oauth/yahoo",
            OAuthProfileResolver.resolve(mobile.copy(issuer = "login.yahoo.com"), key)?.redirectUri)
    }

    @Test fun unavailableAndUnknownProfilesFailClosed() {
        assertNull(OAuthProfileResolver.resolve(mobile.copy(issuer = "login.aol.com"), ClientIdPresets.EMAIL_DESKTOP.key))
        assertNull(OAuthProfileResolver.resolve(mobile.copy(issuer = "unknown"), ClientIdPresets.EMAIL_DESKTOP.key))
        assertNull(OAuthProfileResolver.resolve(mobile, "unrecognized"))
    }

    @Test fun customProfileCanSelectClientWithoutChangingProvider() {
        val custom = requireNotNull(OAuthProfileResolver.resolve(mobile, ClientIdPresets.CUSTOM_KEY, "custom-id", null))
        assertEquals("custom-id", custom.clientId)
        assertEquals(mobile.redirectUri, custom.redirectUri)
        assertEquals(mobile.tokenEndpoint, custom.tokenEndpoint)
    }

    @Test fun customCallbackMustBeReceivableByThisApp() {
        for (redirect in listOf("https://attacker.example/callback", "other.app:/oauth", "http://localhost.evil/callback",
            "http://localhost@evil.example/callback", "http://localhost/callback?state=override", "http://127.0.0.1/#fragment")) {
            assertNull(redirect, OAuthProfileResolver.resolve(mobile, ClientIdPresets.CUSTOM_KEY, "custom", redirect))
        }
        assertNull(OAuthProfileResolver.resolve(mobile, ClientIdPresets.CUSTOM_KEY, "bad\nclient", null))
    }

    @Test fun customLoopbackPreservesRegisteredPathAndPort() {
        val redirect = "http://127.0.0.1:49152/registered/callback"
        assertEquals(redirect, OAuthProfileResolver.resolve(mobile, ClientIdPresets.CUSTOM_KEY, "custom", redirect)?.redirectUri)
        assertTrue(OAuthProfileResolver.isLoopbackRedirect("http://localhost"))
        assertFalse(OAuthProfileResolver.isLoopbackRedirect("http://0.0.0.0"))
        assertFalse(OAuthProfileResolver.isLoopbackRedirect("https://127.0.0.1"))
    }
}
