package app.smallthings.email.core.common.oauth

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class OAuthClientAuthenticationTest {
    private val desktopGoogle = "406964657835-aq8lmia8j95dhl1a2bvharmfk3t1hgqj.apps.googleusercontent.com"

    @Test fun onlyExactCapturedRegistrationGetsInstalledClientAuthentication() {
        assertNotNull(OAuthClientAuthentication.publicClientSecret(desktopGoogle, "https://oauth2.googleapis.com/token"))
        assertNull(OAuthClientAuthentication.publicClientSecret("mobile-client", "https://oauth2.googleapis.com/token"))
        assertNull(OAuthClientAuthentication.publicClientSecret(desktopGoogle, "https://evil.example/token"))
        assertNull(OAuthClientAuthentication.publicClientSecret(desktopGoogle, "http://oauth2.googleapis.com/token"))
        assertNull(OAuthClientAuthentication.publicClientSecret(desktopGoogle, "https://oauth2.googleapis.com.evil/token"))
    }
}
