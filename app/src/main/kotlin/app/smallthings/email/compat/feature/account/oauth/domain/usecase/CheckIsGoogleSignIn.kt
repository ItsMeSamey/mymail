package app.smallthings.email.compat.feature.account.oauth.domain.usecase

import android.content.Intent
import app.smallthings.email.compat.feature.account.oauth.domain.AccountOAuthDomainContract
import app.smallthings.email.compat.feature.account.oauth.domain.AccountOAuthDomainContract.UseCase
import app.smallthings.email.compat.feature.account.oauth.domain.AccountOAuthDomainContract.UseCase.GetOAuthRequestIntent
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationIntentResult
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationResult
import app.smallthings.email.core.common.oauth.OAuthConfiguration
import app.smallthings.email.core.common.oauth.OAuthConfigurationProvider
import app.smallthings.email.legacy.mail.store.imap.ClientIdPresets
import java.net.URI

internal class CheckIsGoogleSignIn : UseCase.CheckIsGoogleSignIn {
    override fun execute(hostname: String): Boolean {
        for (domain in domainList) {
            if (hostname.lowercase().endsWith(domain)) {
                return true
            }
        }

        return false
    }

    private companion object {
        val domainList = listOf(
            ".gmail.com",
            ".googlemail.com",
            ".google.com",
        )
    }
}

class FinishOAuthSignIn(
    private val repository: AccountOAuthDomainContract.AuthorizationRepository,
) : UseCase.FinishOAuthSignIn {
    override suspend fun execute(intent: Intent): AuthorizationResult {
        val response = repository.getAuthorizationResponse(intent)
        val exception = repository.getAuthorizationException(intent)

        return if (response != null) {
            repository.getExchangeToken(response)
        } else if (exception != null) {
            AuthorizationResult.Failure(exception)
        } else {
            AuthorizationResult.Canceled
        }
    }
}

internal class GetOAuthRequestIntent(
    private val repository: AccountOAuthDomainContract.AuthorizationRepository,
    private val configurationProvider: OAuthConfigurationProvider,
) : GetOAuthRequestIntent {
    override fun execute(hostname: String, emailAddress: String): AuthorizationIntentResult =
        execute(hostname, emailAddress, null, null, null)

    override fun execute(
        hostname: String,
        emailAddress: String,
        perAccountPresetKey: String?,
        customOauthClientId: String?,
        customOauthRedirectUri: String?,
    ): AuthorizationIntentResult {
        val base = configurationProvider.getConfiguration(hostname)
            ?: return AuthorizationIntentResult.NotSupported
        val key = perAccountPresetKey?.takeIf { it.isNotEmpty() && it != ClientIdPresets.DEFAULT_KEY }
            ?: ClientIdPresets.EMAIL_MOBILE.key
        val configuration = OAuthProfileResolver.resolve(base, key, customOauthClientId, customOauthRedirectUri)
            ?: return AuthorizationIntentResult.NotSupported
        return repository.getAuthorizationRequestIntent(configuration, emailAddress)
    }
}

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
