package app.smallthings.email.legacy.backends

import android.content.Context
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProvider
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProviderFactory

class RealOAuth2TokenProviderFactory(
    private val context: Context,
) : OAuth2TokenProviderFactory {
    override fun create(authStateStorage: AuthStateStorage): OAuth2TokenProvider {
        return RealOAuth2TokenProvider(context, authStateStorage)
    }
}
