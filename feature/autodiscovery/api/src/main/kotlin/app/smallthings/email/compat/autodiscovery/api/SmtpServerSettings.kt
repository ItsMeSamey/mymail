package app.smallthings.email.compat.autodiscovery.api

import app.smallthings.email.core.common.net.Hostname
import app.smallthings.email.core.common.net.Port

data class SmtpServerSettings(
    val hostname: Hostname,
    val port: Port,
    val connectionSecurity: ConnectionSecurity,
    val authenticationTypes: List<AuthenticationType>,
    val username: String,
) : OutgoingServerSettings
