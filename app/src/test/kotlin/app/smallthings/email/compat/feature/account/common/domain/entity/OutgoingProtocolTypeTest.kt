package app.smallthings.email.compat.feature.account.common.domain.entity

import app.smallthings.email.legacy.mail.ConnectionSecurity
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import org.junit.Test

class OutgoingProtocolTypeTest {

    @Test
    fun `all should contain all protocol types`() {
        val protocolTypes = OutgoingProtocolType.all()

        assertThat(protocolTypes).isEqualTo(
            OutgoingProtocolType.entries,
        )
    }

    @Test
    fun `fromNameOrNull should return right protocol type`() {
        val protocolType = OutgoingProtocolType.fromNameOrNull("smtp")

        assertThat(protocolType).isEqualTo(OutgoingProtocolType.SMTP)
    }

    @Test
    fun `fromNameOrNull should return null for unknown protocol name`() {
        val protocolType = OutgoingProtocolType.fromNameOrNull("unknown")

        assertThat(protocolType).isNull()
    }

    @Test
    fun `defaultConnectionSecurity should provide right default connection security`() {
        val protocolTypeToConnectionSecurity = OutgoingProtocolType.all().associateWith { it.defaultConnectionSecurity }

        assertThat(protocolTypeToConnectionSecurity).isEqualTo(
            mapOf(
                OutgoingProtocolType.SMTP to ConnectionSecurity.SSL_TLS_REQUIRED,
            ),
        )
    }

    @Test
    fun `should provide right default port`() {
        val protocolTypeToPort = OutgoingProtocolType.all()
            .associateWith { it.toDefaultPort(it.defaultConnectionSecurity) }

        assertThat(protocolTypeToPort).isEqualTo(
            mapOf(
                OutgoingProtocolType.SMTP to 465L,
            ),
        )
    }
}
