package app.smallthings.email.compat.feature.account.oauth.domain.usecase

import app.smallthings.email.legacy.mail.store.imap.ClientIdPresets
import java.net.URI
import app.smallthings.email.core.common.oauth.OAuthConfiguration

/** Selects a registration before creating a request. Existing AuthState instances retain their original registration. */
internal object OAuthProfileResolver {
    fun resolve(
        configuration: OAuthConfiguration,
        presetKey: String,
        customClientId: String? = null,
        customRedirectUri: String? = null,
    ): OAuthConfiguration? = when (presetKey) {
        ClientIdPresets.EMAIL_MOBILE.key -> configuration
        ClientIdPresets.EMAIL_DESKTOP.key -> desktop(configuration)
        ClientIdPresets.CUSTOM_KEY -> custom(configuration, customClientId, customRedirectUri)
        else -> null
    }

    private fun desktop(configuration: OAuthConfiguration): OAuthConfiguration? {
        val registration = ClientIdPresets.EMAIL_DESKTOP.oauthIssuerOverrides[configuration.issuer]
            ?: return null
        // These redirects belong to the exact donor client IDs, verified against OAuth2Providers.sys.mjs.
        // AOL's legacy desktop registration only supports a TLS loopback callback, which this app cannot receive.
        val redirect = when (configuration.issuer) {
            "login.aol.com" -> return null
            "login.yahoo.com" -> "net.thunderbird://oauth/yahoo"
            "www.fastmail.com" -> "http://127.0.0.1/fastmail"
            "accounts.google.com", "login.microsoftonline.com", "auth.tb.pro", "auth-stage.tb.pro" ->
                registration.redirectUri
            else -> return null
        }
        return configuration.copy(clientId = registration.clientId, redirectUri = redirect)
    }

    private fun custom(base: OAuthConfiguration, clientId: String?, redirectUri: String?): OAuthConfiguration? {
        val id = clientId?.trim().takeUnless { it.isNullOrEmpty() } ?: base.clientId
        val redirect = redirectUri?.trim().takeUnless { it.isNullOrEmpty() } ?: base.redirectUri
        if (id.length > 2048 || id.any { it.isISOControl() }) return null
        if (redirect != base.redirectUri && !isLoopbackRedirect(redirect)) return null
        return base.copy(clientId = id, redirectUri = redirect)
    }

    fun isLoopbackRedirect(value: String): Boolean = runCatching {
        val uri = URI(value)
        uri.scheme == "http" && uri.host in setOf("localhost", "127.0.0.1") &&
            uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
            (uri.port == -1 || uri.port in 1..65535)
    }.getOrDefault(false)
}
