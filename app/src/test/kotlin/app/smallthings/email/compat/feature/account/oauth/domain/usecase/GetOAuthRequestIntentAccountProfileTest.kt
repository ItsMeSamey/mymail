package app.smallthings.email.compat.feature.account.oauth.domain.usecase

import app.smallthings.email.compat.feature.account.oauth.domain.AccountOAuthDomainContract.AuthorizationRepository
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationIntentResult
import app.smallthings.email.core.common.oauth.OAuthConfiguration
import app.smallthings.email.legacy.mail.store.imap.ClientIdPresets
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

class GetOAuthRequestIntentAccountProfileTest {
    private val mobile = OAuthConfiguration(
        clientId = "retained-mobile-registration",
        scopes = listOf("mail"),
        authorizationEndpoint = "https://accounts.google.com/o/oauth2/v2/auth",
        tokenEndpoint = "https://oauth2.googleapis.com/token",
        redirectUri = "net.thunderbird.android.debug:/oauth2redirect",
        issuer = "accounts.google.com",
    )
    private val desktop = mobile.copy(
        clientId = "406964657835-aq8lmia8j95dhl1a2bvharmfk3t1hgqj.apps.googleusercontent.com",
        redirectUri = "http://localhost",
    )

    @Test
    fun twoArgumentRequestUsesMobileRegistration() {
        val repository = repository()
        subject(repository).execute("imap.gmail.com", "new@example.test")
        verify(repository).getAuthorizationRequestIntent(mobile, "new@example.test")
    }

    @Test
    fun missingEmptyAndLegacyDefaultKeysUseMobileRegistration() {
        for (key in listOf(null, "", ClientIdPresets.DEFAULT_KEY, ClientIdPresets.EMAIL_MOBILE.key)) {
            val repository = repository()
            subject(repository).execute("imap.gmail.com", "mailbox@example.test", key, null, null)
            verify(repository).getAuthorizationRequestIntent(mobile, "mailbox@example.test")
        }
    }

    @Test
    fun explicitDesktopKeepsItsRegistrationAndProviderEndpoints() {
        val repository = repository()
        subject(repository).execute(
            "imap.gmail.com", "desktop@example.test", ClientIdPresets.EMAIL_DESKTOP.key, null, null,
        )
        verify(repository).getAuthorizationRequestIntent(desktop, "desktop@example.test")
    }

    @Test
    fun customMailboxKeepsItsClientAndRedirectWithoutChangingProvider() {
        val repository = repository()
        val redirect = "http://127.0.0.1:49152/registered/callback"
        subject(repository).execute(
            "imap.gmail.com", "custom@example.test", ClientIdPresets.CUSTOM_KEY, "custom-client", redirect,
        )
        verify(repository).getAuthorizationRequestIntent(
            mobile.copy(clientId = "custom-client", redirectUri = redirect), "custom@example.test",
        )
    }

    @Test
    fun oneMailboxSelectionDoesNotChangeAnotherMailboxDefault() {
        val repository = repository()
        val subject = subject(repository)
        subject.execute("imap.gmail.com", "desktop@example.test", ClientIdPresets.EMAIL_DESKTOP.key, null, null)
        subject.execute("imap.gmail.com", "new@example.test", null, null, null)
        verify(repository).getAuthorizationRequestIntent(desktop, "desktop@example.test")
        verify(repository).getAuthorizationRequestIntent(mobile, "new@example.test")
    }

    @Test
    fun unknownMailboxProfileFailsBeforeCreatingAuthorizationRequest() {
        val repository: AuthorizationRepository = mock()
        val result = subject(repository).execute("imap.gmail.com", "unknown@example.test", "unknown", null, null)
        assertEquals(AuthorizationIntentResult.NotSupported, result)
        verifyNoInteractions(repository)
    }

    private fun subject(repository: AuthorizationRepository) = GetOAuthRequestIntent(
        repository = repository,
        configurationProvider = { mobile },
    )

    private fun repository(): AuthorizationRepository = mock<AuthorizationRepository>().also {
        whenever(it.getAuthorizationRequestIntent(any(), any())).thenReturn(AuthorizationIntentResult.NotSupported)
    }
}
