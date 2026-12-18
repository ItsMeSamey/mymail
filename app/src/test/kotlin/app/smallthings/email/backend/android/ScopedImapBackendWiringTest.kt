package app.smallthings.email.legacy.backends

import android.content.Context
import app.smallthings.email.account.fake.FakeAccountData.ACCOUNT_ID
import app.smallthings.email.backend.api.BackendFactory
import app.smallthings.email.backend.api.BackendStorageFactory
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.fake.FakeLegacyAccountManager
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.power.PowerManager
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import app.smallthings.email.legacy.mail.store.imap.IdleRefreshManager
import java.io.IOException
import java.net.Socket
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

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
