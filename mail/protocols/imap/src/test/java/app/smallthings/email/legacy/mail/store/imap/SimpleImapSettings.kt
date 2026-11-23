package app.smallthings.email.legacy.mail.store.imap

import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.legacy.mail.ConnectionSecurity

@Suppress("LongParameterList")
internal class SimpleImapSettings(
    override val host: String,
    override val port: Int = 0,
    override val connectionSecurity: ConnectionSecurity = ConnectionSecurity.NONE,
    override val authType: AuthType,
    override val username: String,
    override val password: String? = null,
    override val useCompression: Boolean = false,
    override val clientInfo: ImapClientInfo? = null,
) : ImapSettings {
    override val clientCertificateAlias: String? = null

    override var pathPrefix: String? = null
    override var pathDelimiter: String? = null

    override fun setCombinedPrefix(prefix: String?) = Unit
}
