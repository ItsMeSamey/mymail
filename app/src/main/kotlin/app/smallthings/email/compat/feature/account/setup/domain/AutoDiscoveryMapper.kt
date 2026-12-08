package app.smallthings.email.compat.feature.account.setup.domain

import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.autodiscovery.api.IncomingServerSettings
import app.smallthings.email.compat.autodiscovery.api.OutgoingServerSettings
import app.smallthings.email.compat.autodiscovery.api.SmtpServerSettings
import app.smallthings.email.compat.autodiscovery.demo.DemoServerSettings
import app.smallthings.email.compat.autodiscovery.api.AuthenticationType
import app.smallthings.email.compat.autodiscovery.api.ConnectionSecurity as DiscoverySecurity
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.store.imap.ImapStoreSettings

fun IncomingServerSettings.toServerSettings(password: String?): ServerSettings {
    return when (this) {
        is ImapServerSettings -> this.toImapServerSettings(password)
        is DemoServerSettings -> this.serverSettings
        else -> throw IllegalArgumentException("Unknown server settings type: $this")
    }
}

private fun ImapServerSettings.toImapServerSettings(password: String?): ServerSettings {
    return ServerSettings(
        type = "imap",
        host = hostname.value,
        port = port.value,
        connectionSecurity = connectionSecurity.stored(),
        authenticationType = authenticationTypes.first().stored(),
        username = username,
        password = password,
        clientCertificateAlias = null,
        extra = ImapStoreSettings.createExtra(
            autoDetectNamespace = true,
            pathPrefix = null,
            useCompression = true,
            sendClientInfo = true,
            clientIdPresetKey = null,
            clientIdCustomName = null,
            clientIdCustomVersion = null,
            clientIdOauthClientId = null,
            clientIdOauthRedirectUri = null,
        ),
    )
}

/**
 * Convert [OutgoingServerSettings] to [ServerSettings].
 *
 * @throws IllegalArgumentException if the server settings type is unknown.
 */
fun OutgoingServerSettings.toServerSettings(password: String?): ServerSettings {
    return when (this) {
        is SmtpServerSettings -> this.toSmtpServerSettings(password)
        is DemoServerSettings -> this.serverSettings
        else -> throw IllegalArgumentException("Unknown server settings type: $this")
    }
}

private fun SmtpServerSettings.toSmtpServerSettings(password: String?): ServerSettings {
    return ServerSettings(
        type = "smtp",
        host = hostname.value,
        port = port.value,
        connectionSecurity = connectionSecurity.stored(),
        authenticationType = authenticationTypes.first().stored(),
        username = username,
        password = password,
        clientCertificateAlias = null,
        extra = emptyMap(),
    )
}

private fun DiscoverySecurity.stored(): ConnectionSecurity = when (this) {
    DiscoverySecurity.StartTLS -> ConnectionSecurity.STARTTLS_REQUIRED
    DiscoverySecurity.TLS -> ConnectionSecurity.SSL_TLS_REQUIRED
}

private fun AuthenticationType.stored(): AuthType = when (this) {
    AuthenticationType.PasswordCleartext -> AuthType.PLAIN
    AuthenticationType.PasswordEncrypted -> AuthType.CRAM_MD5
    AuthenticationType.OAuth2 -> AuthType.XOAUTH2
}
