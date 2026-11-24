package app.smallthings.email.legacy.backends

import android.content.Context
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import app.smallthings.email.legacy.mail.oauth.OAuth2TokenProvider
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import net.openid.appauth.AuthState
import net.openid.appauth.ClientAuthentication
import net.openid.appauth.ClientSecretPost
import net.openid.appauth.NoClientAuthentication
import app.smallthings.email.core.common.oauth.OAuthClientAuthentication
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationException.AuthorizationRequestErrors
import net.openid.appauth.AuthorizationException.GeneralErrors
import net.openid.appauth.AuthorizationService
import app.smallthings.email.legacy.logging.Log
import org.json.JSONException

private const val TAG = "RealOAuth2TokenProvider"

class RealOAuth2TokenProvider(
    context: Context,
    private val authStateStorage: AuthStateStorage,
    private val authService: AuthorizationService = AuthorizationService(context),
) : OAuth2TokenProvider {
    private var requestFreshToken = false

    override val usernames: Set<String>
        get() {
            val idTokenClaims = parseAuthState().parsedIdToken?.additionalClaims.orEmpty()
            return buildSet {
                // https://learn.microsoft.com/en-us/entra/identity-platform/id-token-claims-reference#payload-claims
                // https://docs.azure.cn/en-us/entra/identity-platform/optional-claims-reference
                // requires profile scope
                idTokenClaims["preferred_username"]?.let { add(it.toString()) }
                // requires email scope
                idTokenClaims["email"]?.let { add(it.toString()) }
                // only present for v1.0 tokens
                idTokenClaims["unique_name"]?.let { add(it.toString()) }
                // requires profile scope
                idTokenClaims["upn"]?.let { add(it.toString()) }
                idTokenClaims["verified_primary_email"]?.let { verifiedPrimaryEmail ->
                    when (verifiedPrimaryEmail) {
                        is List<*> -> addAll(verifiedPrimaryEmail.map { it.toString() })
                        else -> add(verifiedPrimaryEmail.toString())
                    }
                }
                idTokenClaims["verified_secondary_email"]?.let { verifiedSecondaryEmail ->
                    when (verifiedSecondaryEmail) {
                        is List<*> -> addAll(verifiedSecondaryEmail.map { it.toString() })
                        else -> add(verifiedSecondaryEmail.toString())
                    }
                }
            }
        }

    @Suppress("TooGenericExceptionCaught")
    override fun getToken(timeoutMillis: Long): String {
        val latch = CountDownLatch(1)
        var token: String? = null
        var exception: AuthorizationException? = null

        val capturedAuthorization = authStateStorage.getAuthorizationState()
            ?: throw AuthenticationFailedException("Login required")
        val authState = deserialize(capturedAuthorization)
        if (requestFreshToken) {
            authState.needsTokenRefresh = true
        }

        val request = authState.lastAuthorizationResponse?.request
        val clientAuthentication: ClientAuthentication = request?.let {
            OAuthClientAuthentication.publicClientSecret(it.clientId, it.configuration.tokenEndpoint.toString())
        }?.let(::ClientSecretPost) ?: NoClientAuthentication.INSTANCE

        try {
            authState.performActionWithFreshTokens(
                authService,
                clientAuthentication,
            ) { accessToken: String?, _, authException: AuthorizationException? ->
                token = accessToken
                exception = authException

                latch.countDown()
            }

            if (!latch.await(timeoutMillis, TimeUnit.MILLISECONDS)) {
                throw java.net.SocketTimeoutException("Timed out refreshing authorization")
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Authorization refresh interrupted", e)
        } catch (e: IOException) {
            // A late callback only completes local variables. It cannot change stored authorization.
            throw e
        } catch (_: Exception) {
            Log.w(TAG, "Unable to refresh authorization. Clearing the current authorization state.")

            if (!authStateStorage.updateAuthorizationStateIfUnchanged(capturedAuthorization, authorizationState = null)) {
                throw IOException("Authorization changed; retry the connection")
            }

            throw AuthenticationFailedException("Failed to fetch an access token")
        }

        val authException = exception
        if (authException == GeneralErrors.NETWORK_ERROR ||
            authException == GeneralErrors.SERVER_ERROR ||
            authException == AuthorizationRequestErrors.SERVER_ERROR ||
            authException == AuthorizationRequestErrors.TEMPORARILY_UNAVAILABLE
        ) {
            throw IOException("Error while fetching an access token")
        } else if (authException != null) {
            if (!authStateStorage.updateAuthorizationStateIfUnchanged(capturedAuthorization, authorizationState = null)) {
                throw IOException("Authorization changed; retry the connection")
            }

            throw AuthenticationFailedException(
                message = "Failed to fetch an access token",
                messageFromServer = authException.error,
            )
        }

        val accessToken = token ?: throw AuthenticationFailedException("Failed to fetch an access token")
        // Check even cached/same access tokens; refresh tokens can rotate without changing the access token.
        if (!authStateStorage.updateAuthorizationStateIfUnchanged(capturedAuthorization, authState.jsonSerializeString())) {
            throw IOException("Authorization changed; retry the connection")
        }
        requestFreshToken = false
        return accessToken
    }

    override fun invalidateToken() {
        requestFreshToken = true
    }

    private fun parseAuthState(): AuthState {
        return authStateStorage
            .getAuthorizationState()
            ?.let(::deserialize)
            ?: throw AuthenticationFailedException("Login required")
    }

    private fun deserialize(serialized: String): AuthState {
        return try {
            AuthState.jsonDeserialize(serialized)
        } catch (_: JSONException) {
            throw AuthenticationFailedException("Stored authorization is invalid")
        }
    }
}
