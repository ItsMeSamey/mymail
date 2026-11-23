package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery.fake

import app.smallthings.email.compat.autodiscovery.api.AuthenticationType
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.api.ConnectionSecurity
import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.autodiscovery.api.SmtpServerSettings
import app.smallthings.email.core.common.net.toHostname
import app.smallthings.email.core.common.net.toPort

internal fun fakeAutoDiscoveryResultSettings(isTrusted: Boolean) =
    AutoDiscoveryResult.Settings(
        incomingServerSettings = ImapServerSettings(
            hostname = "imap.example.com".toHostname(),
            port = 993.toPort(),
            connectionSecurity = ConnectionSecurity.TLS,
            authenticationTypes = listOf(AuthenticationType.PasswordEncrypted),
            username = "",
        ),
        outgoingServerSettings = SmtpServerSettings(
            hostname = "smtp.example.com".toHostname(),
            port = 465.toPort(),
            connectionSecurity = ConnectionSecurity.TLS,
            authenticationTypes = listOf(AuthenticationType.PasswordEncrypted),
            username = "",
        ),
        isTrusted = isTrusted,
        source = "preview",
    )
