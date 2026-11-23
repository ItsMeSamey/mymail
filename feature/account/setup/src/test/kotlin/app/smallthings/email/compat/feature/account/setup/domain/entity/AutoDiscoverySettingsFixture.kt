package app.smallthings.email.compat.feature.account.setup.domain.entity

import app.smallthings.email.compat.autodiscovery.api.AuthenticationType
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.api.ConnectionSecurity
import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.autodiscovery.api.SmtpServerSettings
import app.smallthings.email.core.common.net.toHostname
import app.smallthings.email.core.common.net.toPort

object AutoDiscoverySettingsFixture {

    val settings = AutoDiscoveryResult.Settings(
        incomingServerSettings = ImapServerSettings(
            hostname = "incoming.example.com".toHostname(),
            port = 123.toPort(),
            connectionSecurity = ConnectionSecurity.TLS,
            authenticationTypes = listOf(AuthenticationType.PasswordEncrypted),
            username = "incoming_username",
        ),
        outgoingServerSettings = SmtpServerSettings(
            hostname = "outgoing.example.com".toHostname(),
            port = 456.toPort(),
            connectionSecurity = ConnectionSecurity.TLS,
            authenticationTypes = listOf(AuthenticationType.PasswordEncrypted),
            username = "outgoing_username",
        ),
        isTrusted = true,
        source = "test",
    )
}
