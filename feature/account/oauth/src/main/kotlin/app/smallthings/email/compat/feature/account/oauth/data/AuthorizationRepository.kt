package app.smallthings.email.compat.feature.account.oauth.data

import android.content.Intent
import android.content.Context
import app.smallthings.email.compat.feature.account.oauth.data.loopback.LoopbackOAuthActivity
import app.smallthings.email.compat.feature.account.oauth.domain.usecase.OAuthProfileResolver
import net.openid.appauth.ClientAuthentication
import net.openid.appauth.ClientSecretPost
import net.openid.appauth.NoClientAuthentication
import app.smallthings.email.core.common.oauth.OAuthClientAuthentication
import androidx.core.net.toUri
import app.smallthings.email.compat.feature.account.oauth.domain.AccountOAuthDomainContract
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationIntentResult
import app.smallthings.email.compat.feature.account.oauth.domain.entity.AuthorizationResult
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.CodeVerifierUtil
import net.openid.appauth.ResponseTypeValues
import app.smallthings.email.core.common.oauth.OAuthConfiguration
import app.smallthings.email.legacy.logging.Log

private const val TAG = "AuthorizationRepository"

class AuthorizationRepository(
    private val service: AuthorizationService,
    private val context: Context? = null,
) : AccountOAuthDomainContract.AuthorizationRepository {

    override fun getAuthorizationRequestIntent(
        configuration: OAuthConfiguration,
        emailAddress: String,
    ): AuthorizationIntentResult {
        return AuthorizationIntentResult.Success(
            createAuthorizationRequestIntent(configuration, emailAddress),
        )
    }

    override suspend fun getAuthorizationResponse(intent: Intent): AuthorizationResponse? {
        return try {
            AuthorizationResponse.fromIntent(intent)
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, e, "Error deserializing AuthorizationResponse")
            null
        }
    }

    override suspend fun getAuthorizationException(intent: Intent): AuthorizationException? {
        return try {
            AuthorizationException.fromIntent(intent)
        } catch (e: IllegalArgumentException) {
            Log.e(TAG, e, "Error deserializing AuthorizationException")
            null
        }
    }

    override suspend fun getExchangeToken(
        response: AuthorizationResponse,
    ): AuthorizationResult = suspendCoroutine { continuation ->
        val tokenRequest = response.createTokenExchangeRequest()

        val clientAuthentication: ClientAuthentication = OAuthClientAuthentication.publicClientSecret(
            tokenRequest.clientId, tokenRequest.configuration.tokenEndpoint.toString(),
        )?.let(::ClientSecretPost) ?: NoClientAuthentication.INSTANCE
        service.performTokenRequest(tokenRequest, clientAuthentication) { tokenResponse, authorizationException ->
            val result = if (authorizationException != null) {
                AuthorizationResult.Failure(authorizationException)
            } else if (tokenResponse != null) {
                val authState = AuthState(response, tokenResponse, null)
                AuthorizationResult.Success(authState.toAuthorizationState())
            } else {
                AuthorizationResult.Failure(Exception("Unknown error"))
            }

            continuation.resume(result)
        }
    }

    private fun createAuthorizationRequestIntent(configuration: OAuthConfiguration, emailAddress: String): Intent {
        val serviceConfig = AuthorizationServiceConfiguration(
            configuration.authorizationEndpoint.toUri(),
            configuration.tokenEndpoint.toUri(),
        )

        val authRequestBuilder = AuthorizationRequest.Builder(
            serviceConfig,
            configuration.clientId,
            ResponseTypeValues.CODE,
            configuration.redirectUri.toUri(),
        )

        val codeVerifier = CodeVerifierUtil.generateRandomCodeVerifier()

        val authRequest = authRequestBuilder
            .setScope(configuration.scopes.joinToString(" "))
            .setCodeVerifier(codeVerifier)
            .apply {
                if (emailAddress.isNotBlank()) {
                    setLoginHint(emailAddress)
                }
            }
            .build()

        return if (OAuthProfileResolver.isLoopbackRedirect(configuration.redirectUri)) {
            LoopbackOAuthActivity.createIntent(checkNotNull(context), authRequest)
        } else {
            service.getAuthorizationRequestIntent(authRequest)
        }
    }
}
