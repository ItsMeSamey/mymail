package app.smallthings.email.compat.feature.account.common.domain.entity

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.legacy.mail.ConnectionSecurity
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class ConnectionSecurityTest {

    @Test
    fun `should provide right default smtp port`() {
        val connectionSecurities = ConnectionSecurity.entries

        for (security in connectionSecurities) {
            val port = ServerProtocol.Smtp.defaultPort(security)

            assertThat(port).isEqualTo(
                when (security) {
                    ConnectionSecurity.NONE -> 587L
                    ConnectionSecurity.STARTTLS_REQUIRED -> 587L
                    ConnectionSecurity.SSL_TLS_REQUIRED -> 465L
                },
            )
        }
    }

    @Test
    fun `should provide right default imap port`() {
        val connectionSecurities = ConnectionSecurity.entries

        for (security in connectionSecurities) {
            val port = ServerProtocol.Imap.defaultPort(security)

            assertThat(port).isEqualTo(
                when (security) {
                    ConnectionSecurity.NONE -> 143L
                    ConnectionSecurity.STARTTLS_REQUIRED -> 143L
                    ConnectionSecurity.SSL_TLS_REQUIRED -> 993L
                },
            )
        }
    }

    @Test
    fun `should provide right default pop3 port`() {
        val connectionSecurities = ConnectionSecurity.entries

        for (security in connectionSecurities) {
            val port = ServerProtocol.Pop3.defaultPort(security)

            assertThat(port).isEqualTo(
                when (security) {
                    ConnectionSecurity.NONE -> 110L
                    ConnectionSecurity.STARTTLS_REQUIRED -> 110L
                    ConnectionSecurity.SSL_TLS_REQUIRED -> 995L
                },
            )
        }
    }

    @Test
    fun `picker keeps the persisted wire names and order`() {
        assertThat(ConnectionSecurity.entries.map { it.name }).isEqualTo(
            listOf("NONE", "STARTTLS_REQUIRED", "SSL_TLS_REQUIRED"),
        )
    }
}
