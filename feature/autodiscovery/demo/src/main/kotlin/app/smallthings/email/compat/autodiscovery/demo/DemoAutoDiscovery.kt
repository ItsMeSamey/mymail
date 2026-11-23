package app.smallthings.email.compat.autodiscovery.demo

import app.smallthings.email.compat.autodiscovery.api.AutoDiscovery
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryRunnable
import app.smallthings.email.compat.autodiscovery.api.IncomingServerSettings
import app.smallthings.email.compat.autodiscovery.api.OutgoingServerSettings
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.core.common.mail.EmailAddress
import app.smallthings.email.core.common.mail.toDomain

class DemoAutoDiscovery : AutoDiscovery {
    override fun initDiscovery(email: EmailAddress): List<AutoDiscoveryRunnable> {
        val domain = email.domain.toDomain()

        return listOf(
            AutoDiscoveryRunnable {
                if (domain.value == "example.com") {
                    AutoDiscoveryResult.Settings(
                        incomingServerSettings = DemoServerSettings,
                        outgoingServerSettings = DemoServerSettings,
                        isTrusted = true,
                        source = "DemoAutoDiscovery",
                    )
                } else {
                    AutoDiscoveryResult.NoUsableSettingsFound
                }
            },
        )
    }
}

object DemoServerSettings : IncomingServerSettings, OutgoingServerSettings {
    val serverSettings = ServerSettings(
        type = "demo",
        host = "irrelevant",
        port = 23,
        connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
        authenticationType = AuthType.PLAIN,
        username = "irrelevant",
        password = "irrelevant",
        clientCertificateAlias = null,
    )
}
