package app.smallthings.email.compat.feature.account.oauth.domain.usecase

import app.smallthings.email.legacy.mail.store.imap.ClientIdPresets
import app.smallthings.email.core.common.oauth.OAuthConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
