package app.smallthings.email.compat.feature.account.setup.domain.entity

import app.smallthings.email.compat.autodiscovery.api.AuthenticationType
import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.feature.account.common.domain.entity.IncomingProtocolType
import assertk.assertThat
import assertk.assertions.isEqualTo
import app.smallthings.email.core.common.net.toHostname
import app.smallthings.email.core.common.net.toPort
import org.junit.Test

class IncomingServerSettingsExtensionKtTest {

    @Test
    fun `should map all ImapServerSettings to IncomingProtocolType IMAP`() {
        val imapServerSettings = ImapServerSettings(
            hostname = "example.com".toHostname(),
            port = 993.toPort(),
            connectionSecurity = AutoDiscoveryConnectionSecurity.TLS,
            authenticationTypes = listOf(AuthenticationType.PasswordCleartext),
            username = "username",
        )

        assertThat(imapServerSettings.toIncomingProtocolType()).isEqualTo(IncomingProtocolType.IMAP)
    }
}
