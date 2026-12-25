package app.smallthings.email.legacy.backends

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import app.smallthings.email.account.fake.FakeAccountData.ACCOUNT_ID
import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.core.android.account.Expunge
import app.smallthings.email.core.android.account.Identity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.storage.profile.AvatarDto
import app.smallthings.email.feature.account.storage.profile.AvatarTypeDto
import app.smallthings.email.feature.account.storage.profile.ProfileDto
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.AuthenticationFailedException
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage
import app.smallthings.email.legacy.mail.power.PowerManager
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshManager
import app.smallthings.email.legacy.mail.store.imap.ImapClientInfo
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import java.io.IOException
import java.net.Socket
import java.net.SocketTimeoutException
import kotlinx.coroutines.Dispatchers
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
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

class AccountImapStoreConfigTest {
    private val account = createAccount(AccountIdFactory.create())
    private val accountManager = FakeLegacyAccountManager(listOf(account))

    private val testSubject = AccountImapStoreConfig(
        accountManager = accountManager,
        accountId = account.id,
        clientInfo = ImapClientInfo(appName = "App", appVersion = "1.0"),
    )

    @Test
    fun `should use settings changed after the config was created`() {
        // Arrange
        assertThat(testSubject.isSubscribedFoldersOnly()).isFalse()
        assertThat(testSubject.isExpungeImmediately()).isFalse()

        // Act
        accountManager.updateSync(account.id) {
            it.copy(isSubscribedFoldersOnly = true, expungePolicy = Expunge.EXPUNGE_IMMEDIATELY)
        }

        // Assert
        assertThat(testSubject.isSubscribedFoldersOnly()).isTrue()
        assertThat(testSubject.isExpungeImmediately()).isTrue()
    }

    @Test
    fun `should return false for a removed account`() {
        val testSubject = AccountImapStoreConfig(
            accountManager = FakeLegacyAccountManager(),
            accountId = account.id,
            clientInfo = ImapClientInfo(appName = "App", appVersion = "1.0"),
        )

        assertThat(testSubject.isSubscribedFoldersOnly()).isFalse()
        assertThat(testSubject.isExpungeImmediately()).isFalse()
    }

    @Test
    fun `cached backend reads its mailbox identity and privacy changes`() {
        val provider = testSubject.clientInfoProvider()
        assertThat(provider()?.appName).isEqualTo("Thunderbird for Android")
        accountManager.updateSync(account.id) {
            it.copy(incomingServerSettings = it.incomingServerSettings.copy(
                extra = mapOf("clientIdPresetKey" to "thunderbird_desktop"),
            ))
        }
        assertThat(provider()?.appName).isEqualTo("Thunderbird")
        accountManager.updateSync(account.id) { it.copy(isHideUserAgent = true) }
        assertThat(provider()).isNull()
        accountManager.updateSync(account.id) { it.copy(isHideUserAgent = false, isSendClientInfoEnabled = false) }
        assertThat(provider()).isNull()
    }

    @Test
    fun `another mailbox does not change this backend identity`() {
        val other = createAccount(AccountIdFactory.create()).copy(
            incomingServerSettings = account.incomingServerSettings.copy(
                extra = mapOf("clientIdPresetKey" to "thunderbird_desktop"),
            ),
            isHideUserAgent = true,
        )
        val manager = FakeLegacyAccountManager(listOf(account, other))
        val config = AccountImapStoreConfig(manager, account.id, ImapClientInfo("App", "1"))
        val otherConfig = AccountImapStoreConfig(manager, other.id, ImapClientInfo("App", "1"))
        assertThat(config.clientInfoProvider()()?.appName).isEqualTo("Thunderbird for Android")
        assertThat(otherConfig.clientInfoProvider()()).isNull()
        manager.updateSync(other.id) { it.copy(isHideUserAgent = false) }
        assertThat(otherConfig.clientInfoProvider()()?.appName).isEqualTo("Thunderbird")
        assertThat(config.clientInfoProvider()()?.appName).isEqualTo("Thunderbird for Android")
    }

    private fun createAccount(accountId: AccountId): LegacyAccount {
        val serverSettings = ServerSettings(
            type = "imap",
            host = "imap.example.org",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "username",
            password = "password",
            clientCertificateAlias = null,
        )
        return LegacyAccount(
            id = accountId,
            name = "Account",
            email = "user@example.com",
            profile = ProfileDto(
                id = accountId,
                name = "Account",
                color = -1,
                avatar = AvatarDto(
                    accountId = accountId,
                    avatarType = AvatarTypeDto.MONOGRAM,
                    avatarMonogram = "AC",
                    avatarImageUri = null,
                    avatarIconName = null,
                ),
            ),
            incomingServerSettings = serverSettings,
            outgoingServerSettings = serverSettings.copy(type = "smtp", port = 587),
            identities = listOf(Identity(email = "user@example.com")),
            isSubscribedFoldersOnly = false,
            expungePolicy = Expunge.EXPUNGE_MANUALLY,
        )
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AndroidAlarmManagerTest {
    @Test
    fun retiredBroadcastCannotConsumeReplacementEvenIfSystemCancellationFails() {
        val context = RuntimeEnvironment.getApplication()
        val system = mock<AlarmManager>()
        val alarms = AndroidAlarmManager(context, system, Dispatchers.Unconfined)
        val calls = mutableListOf<Int>()
        fun scheduled(time: Long): PendingIntent {
            val operation = argumentCaptor<PendingIntent>()
            verify(system).setExactAndAllowWhileIdle(
                eq(AlarmManager.ELAPSED_REALTIME_WAKEUP), eq(time), operation.capture(),
            )
            return operation.firstValue
        }
        fun deliver(intent: Intent) {
            context.sendBroadcast(Intent(intent))
            shadowOf(Looper.getMainLooper()).idle()
        }

        alarms.setAlarm(500_000L) { calls.add(1) }
        val old = scheduled(500_000L)
        val stale = Intent(shadowOf(old).savedIntent)
        doThrow(SecurityException()).whenever(system).cancel(old)
        alarms.setAlarm(200_000L) { calls.add(2) }
        val live = scheduled(200_000L)
        val fresh = Intent(shadowOf(live).savedIntent)
        assertNotEquals(stale.data, fresh.data)
        verify(system).cancel(old)
        deliver(stale)
        assertEquals(emptyList<Int>(), calls)
        deliver(fresh)
        deliver(fresh)
        assertEquals(listOf(2), calls)
        alarms.setAlarm(800_000L) { calls.add(3) }
        val last = scheduled(800_000L)
        val queued = Intent(shadowOf(last).savedIntent)
        alarms.cancelAlarm()
        verify(system).cancel(last)
        deliver(queued)
        assertEquals(listOf(2), calls)
    }
}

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

class ScopedImapBackendWiringTest {
    @Test
    fun confirmedDeleteUsesOriginalTlsEndpointAndOrdinaryBackendUsesCurrentEndpoint() {
        Log.logger = TestLogger()
        val initial = ServerSettings(
            type = "imap", host = "192.0.2.10", port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED, authenticationType = AuthType.PLAIN,
            username = "first", password = null, clientCertificateAlias = null,
        )
        val confirmed = LegacyAccount(
            id = ACCOUNT_ID, name = "Synthetic", email = "synthetic@example.invalid",
            profile = mock { on { name } doReturn "Synthetic" },
            incomingServerSettings = initial,
            outgoingServerSettings = initial.copy(type = "smtp", port = 465),
            identities = emptyList(), isFinishedSetup = true,
        )
        val current = confirmed.copy(incomingServerSettings = initial.copy(host = "192.0.2.20", port = 1993, username = "second"))
        val accounts = FakeLegacyAccountManager(listOf(confirmed))
        val observed = mutableListOf<Pair<String, Int>>()
        val transport = object : TrustedSocketFactory {
            override fun createSocket(socket: Socket?, host: String, port: Int, clientCertificateAlias: String?): Socket {
                // Numeric documentation addresses bypass DNS. No socket is constructed or connected.
                observed += host to port
                throw IOException("Synthetic connection boundary")
            }
        }
        val storage = mock<BackendStorage>()
        val storageFactory = mock<BackendStorageFactory> { on { createBackendStorage(ACCOUNT_ID) } doReturn storage }
        val dependencies = module {
            single<Map<String, BackendFactory>>(named("developmentBackends")) { emptyMap() }
            single<String>(named("ClientInfoAppName")) { "test" }
            single<String>(named("ClientInfoAppVersion")) { "1" }
            single<LegacyAccountManager> { accounts }
            single<BackendStorageFactory> { storageFactory }
            single<TrustedSocketFactory> { transport }
            single<Context> { mock() }
            single<PowerManager> { mock() }
            single<IdleRefreshManager> { mock() }
        }
        val app = koinApplication { modules(backendsModule, dependencies) }
        try {
            val manager = app.koin.get<BackendManager>()
            accounts.updateSync(ACCOUNT_ID) { current }
            assertThrows(MessagingException::class.java) { manager.deleteAllMessages(confirmed, "Trash") }
            assertThrows(MessagingException::class.java) { manager.getBackend(ACCOUNT_ID).deleteAllMessages("Trash") }
            assertEquals(listOf("192.0.2.10" to 993, "192.0.2.20" to 1993), observed)
        } finally {
            app.close()
        }
    }
}
