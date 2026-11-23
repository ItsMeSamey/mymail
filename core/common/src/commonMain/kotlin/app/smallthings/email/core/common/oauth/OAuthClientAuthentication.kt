package app.smallthings.email.core.common.oauth

/**
 * Public installed-application credentials published with the matching desktop registration.
 * Selection uses the captured request, never the user's current profile preference.
 */
object OAuthClientAuthentication {
    fun publicClientSecret(clientId: String, tokenEndpoint: String): String? {
        return if (
            clientId == "406964657835-aq8lmia8j95dhl1a2bvharmfk3t1hgqj.apps.googleusercontent.com" &&
            tokenEndpoint in setOf(
                "https://oauth2.googleapis.com/token",
                "https://www.googleapis.com/oauth2/v3/token",
            )
        ) {
            "kSmqreRr0qwBWJgbf5Y-PjSU"
        } else {
            null
        }
    }
}
