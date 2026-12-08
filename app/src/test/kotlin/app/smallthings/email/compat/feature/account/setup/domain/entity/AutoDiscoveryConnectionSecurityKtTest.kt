package app.smallthings.email.compat.feature.account.setup.domain.entity

import app.smallthings.email.legacy.mail.ConnectionSecurity
import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.Test

class AutoDiscoveryConnectionSecurityKtTest {

    @Test
    fun `should map all AutoDiscoveryConnectionSecurities`() {
        val securities = AutoDiscoveryConnectionSecurity.entries

        for (security in securities) {
            val connectionSecurity = security.toConnectionSecurity()

            assertThat(connectionSecurity).isEqualTo(
                when (security) {
                    AutoDiscoveryConnectionSecurity.StartTLS -> ConnectionSecurity.STARTTLS_REQUIRED
                    AutoDiscoveryConnectionSecurity.TLS -> ConnectionSecurity.SSL_TLS_REQUIRED
                },
            )
        }
    }
}
