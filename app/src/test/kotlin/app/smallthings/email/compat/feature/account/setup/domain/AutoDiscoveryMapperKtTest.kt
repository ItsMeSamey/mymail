package app.smallthings.email.compat.feature.account.setup.domain

import app.smallthings.email.compat.autodiscovery.api.AuthenticationType
import app.smallthings.email.compat.autodiscovery.api.ConnectionSecurity as DiscoverySecurity
import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.autodiscovery.api.IncomingServerSettings
import app.smallthings.email.compat.autodiscovery.api.OutgoingServerSettings
import app.smallthings.email.compat.autodiscovery.api.SmtpServerSettings
import app.smallthings.email.legacy.mail.ConnectionSecurity
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings
import app.smallthings.email.core.common.net.Hostname
import app.smallthings.email.core.common.net.Port
import org.junit.Test

class AutoDiscoveryMapperKtTest {

    @Test
    fun `both protocols retain the first admitted method and the advertised transport`() {
        val host = Hostname("mail.example.invalid")
        for (security in DiscoverySecurity.entries) {
            val transport = when (security) {
                DiscoverySecurity.StartTLS -> ConnectionSecurity.STARTTLS_REQUIRED
                DiscoverySecurity.TLS -> ConnectionSecurity.SSL_TLS_REQUIRED
            }
            for (first in AuthenticationType.entries) {
                val methods = listOf(first) + AuthenticationType.entries.filterNot { it == first }
                val expected = when (first) {
                    AuthenticationType.PasswordCleartext -> AuthType.PLAIN
                    AuthenticationType.PasswordEncrypted -> AuthType.CRAM_MD5
                    AuthenticationType.OAuth2 -> AuthType.XOAUTH2
                }
                val incoming = ImapServerSettings(host, Port(1993), security, methods, "person")
                val outgoing = SmtpServerSettings(host, Port(1587), security, methods, "person")
                for ((candidate, port) in listOf(incoming.toServerSettings(null) to 1993, outgoing.toServerSettings(null) to 1587)) {
                    assertThat(candidate.authenticationType).isEqualTo(expected)
                    assertThat(candidate.connectionSecurity).isEqualTo(transport)
                    assertThat(candidate.port).isEqualTo(port)
                    assertThat(candidate.username).isEqualTo("person")
                    assertThat(candidate.password).isEqualTo(null)
                }
            }
        }
    }

    @Test
    fun `should map IncomingServerSettings to ServerSettings`() {
        val incomingServerSettings = ImapServerSettings(
            hostname = Hostname("imap.example.org"),
            port = Port(993),
            connectionSecurity = DiscoverySecurity.TLS,
            authenticationTypes = listOf(AuthenticationType.PasswordCleartext),
            username = "user",
        )
        val password = "password"

        val serverSettings = incomingServerSettings.toServerSettings(password)

        assertThat(serverSettings).isEqualTo(
            ServerSettings(
                type = "imap",
                host = "imap.example.org",
                port = 993,
                connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
                authenticationType = AuthType.PLAIN,
                username = "user",
                password = "password",
                clientCertificateAlias = null,
                extra = ImapStoreSettings.createExtra(
                    autoDetectNamespace = true,
                    pathPrefix = null,
                    useCompression = true,
                    sendClientInfo = true,
                ),
            ),
        )
    }

    @Test
    fun `should throw error when IncomingServerSettings not known`() {
        val incomingServerSettings = object : IncomingServerSettings {}

        assertFailure {
            incomingServerSettings.toServerSettings("password")
        }.isInstanceOf<IllegalArgumentException>()
    }

    @Test
    fun `should map OutgoingServerSettings to ServerSettings`() {
        val outgoingServerSettings = SmtpServerSettings(
            hostname = Hostname("smtp.example.org"),
            port = Port(587),
            connectionSecurity = DiscoverySecurity.StartTLS,
            authenticationTypes = listOf(AuthenticationType.PasswordCleartext),
            username = "user",
        )
        val password = "password"

        val serverSettings = outgoingServerSettings.toServerSettings(password)

        assertThat(serverSettings).isEqualTo(
            ServerSettings(
                type = "smtp",
                host = "smtp.example.org",
                port = 587,
                connectionSecurity = ConnectionSecurity.STARTTLS_REQUIRED,
                authenticationType = AuthType.PLAIN,
                username = "user",
                password = "password",
                clientCertificateAlias = null,
                extra = emptyMap(),
            ),
        )
    }

    @Test
    fun `should throw error when OutgoingServerSettings not known`() {
        val outgoingServerSettings = object : OutgoingServerSettings {}

        assertFailure {
            outgoingServerSettings.toServerSettings("password")
        }.isInstanceOf<IllegalArgumentException>()
    }
}
