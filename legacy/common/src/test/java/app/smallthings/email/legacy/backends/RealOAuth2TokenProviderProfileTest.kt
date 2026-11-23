package app.smallthings.email.legacy.backends

import android.net.Uri
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import java.io.IOException
import java.net.SocketTimeoutException
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.ClientAuthentication
import net.openid.appauth.ResponseTypeValues
import net.openid.appauth.TokenRequest
import net.openid.appauth.TokenResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class RealOAuth2TokenProviderProfileTest {
    @Test fun cachedTokenIsRejectedIfAccountAuthorizationChangedBeforeReturn() {
        val oldState = state(expired = false)
        val storage = Storage(oldState).apply { beforeCompare = { current = "new-profile-authorization" } }
        val provider = provider(storage, mock())

        assertThrows(IOException::class.java) { provider.getToken(100) }
        assertEquals("new-profile-authorization", storage.current)
    }

    @Test fun rotatedRefreshTokenIsSavedEvenWhenAccessTokenIsUnchanged() {
        val storage = Storage(state(expired = true))
        val service = mock<AuthorizationService>()
        doAnswer { call ->
            val request = call.getArgument<TokenRequest>(0)
            call.getArgument<AuthorizationService.TokenResponseCallback>(2).onTokenRequestCompleted(
                token(request, "rotated-refresh"), null,
            )
            null
        }.whenever(service).performTokenRequest(any(), any<ClientAuthentication>(), any())

        assertEquals("same-access", provider(storage, service).getToken(100))
        assertEquals("rotated-refresh", AuthState.jsonDeserialize(requireNotNull(storage.current)).refreshToken)
    }

    @Test fun timeoutAndLateSuccessDoNotWriteAuthorization() {
        val captured = state(expired = true)
        val storage = Storage(captured)
        val service = mock<AuthorizationService>()
        var callback: AuthorizationService.TokenResponseCallback? = null
        var request: TokenRequest? = null
        doAnswer { call ->
            request = call.getArgument(0)
            callback = call.getArgument(2)
            null
        }.whenever(service).performTokenRequest(any(), any<ClientAuthentication>(), any())

        assertThrows(SocketTimeoutException::class.java) { provider(storage, service).getToken(1) }
        callback!!.onTokenRequestCompleted(token(requireNotNull(request), "late-refresh"), null)
        assertEquals(captured, storage.current)
        assertEquals(0, storage.successfulWrites)
    }

    @Test fun staleRefreshFailureCannotClearNewAuthorization() {
        val storage = Storage(state(expired = true))
        val service = mock<AuthorizationService>()
        doAnswer { call ->
            storage.current = "new-profile-authorization"
            call.getArgument<AuthorizationService.TokenResponseCallback>(2).onTokenRequestCompleted(
                null, AuthorizationException.TokenRequestErrors.INVALID_GRANT,
            )
            null
        }.whenever(service).performTokenRequest(any(), any<ClientAuthentication>(), any())

        assertThrows(IOException::class.java) { provider(storage, service).getToken(100) }
        assertEquals("new-profile-authorization", storage.current)
    }

    @Test fun revokedRefreshCredentialRequiresSignInAndClearsOnlyItsCapturedState() {
        val storage = Storage(state(expired = true))
        val service = mock<AuthorizationService>()
        doAnswer { call ->
            call.getArgument<AuthorizationService.TokenResponseCallback>(2).onTokenRequestCompleted(
                null, AuthorizationException.TokenRequestErrors.INVALID_GRANT,
            )
            null
        }.whenever(service).performTokenRequest(any(), any<ClientAuthentication>(), any())

        assertThrows(AuthenticationFailedException::class.java) { provider(storage, service).getToken(100) }
        assertEquals(null, storage.current)
        assertEquals(1, storage.successfulWrites)
    }

    @Test fun temporaryRefreshNetworkFailureKeepsAuthorizationForRetry() {
        val captured = state(expired = true)
        val storage = Storage(captured)
        val service = mock<AuthorizationService>()
        doAnswer { call ->
            call.getArgument<AuthorizationService.TokenResponseCallback>(2).onTokenRequestCompleted(
                null, AuthorizationException.GeneralErrors.NETWORK_ERROR,
            )
            null
        }.whenever(service).performTokenRequest(any(), any<ClientAuthentication>(), any())

        assertThrows(IOException::class.java) { provider(storage, service).getToken(100) }
        assertEquals(captured, storage.current)
        assertEquals(0, storage.successfulWrites)
    }

    private fun provider(storage: Storage, service: AuthorizationService) = RealOAuth2TokenProvider(
        RuntimeEnvironment.getApplication(), storage, service,
    )

    private fun state(expired: Boolean): String {
        val request = AuthorizationRequest.Builder(
            AuthorizationServiceConfiguration(
                Uri.parse("https://provider.example/authorize"), Uri.parse("https://provider.example/token"),
            ),
            "original-client", ResponseTypeValues.CODE, Uri.parse("email:/callback"),
        ).build()
        val response = AuthorizationResponse.Builder(request).setAuthorizationCode("code").build()
        val token = TokenResponse.Builder(response.createTokenExchangeRequest())
            .setTokenType("Bearer")
            .setAccessToken("same-access")
            .setRefreshToken("original-refresh")
            .setAccessTokenExpirationTime(if (expired) 1L else System.currentTimeMillis() + 3_600_000)
            .build()
        return AuthState(response, token, null).jsonSerializeString()
    }

    private fun token(request: TokenRequest, refresh: String) = TokenResponse.Builder(request)
        .setTokenType("Bearer")
        .setAccessToken("same-access")
        .setRefreshToken(refresh)
        .setAccessTokenExpirationTime(System.currentTimeMillis() + 3_600_000)
        .build()

    private class Storage(var current: String?) : AuthStateStorage {
        var successfulWrites = 0
        var beforeCompare: (() -> Unit)? = null
        override fun getAuthorizationState() = current
        override fun updateAuthorizationState(authorizationState: String?) { current = authorizationState }
        override fun updateAuthorizationStateIfUnchanged(expected: String?, authorizationState: String?): Boolean {
            beforeCompare?.invoke()
            beforeCompare = null
            return if (current == expected) {
                current = authorizationState
                successfulWrites++
                true
            } else false
        }
    }
}
