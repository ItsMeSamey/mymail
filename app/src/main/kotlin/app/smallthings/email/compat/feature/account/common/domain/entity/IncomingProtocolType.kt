package app.smallthings.email.compat.feature.account.common.domain.entity

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.legacy.mail.ConnectionSecurity
import app.smallthings.email.core.common.mail.Protocols

enum class IncomingProtocolType(
    val defaultName: String,
    val defaultConnectionSecurity: ConnectionSecurity,
) {
    IMAP(Protocols.IMAP, ConnectionSecurity.SSL_TLS_REQUIRED),
    POP3(Protocols.POP3, ConnectionSecurity.SSL_TLS_REQUIRED),
    ;

    companion object {
        val DEFAULT = IMAP

        fun all(): List<IncomingProtocolType> = entries

        fun fromName(name: String): IncomingProtocolType {
            return fromNameOrNull(name) ?: throw IllegalArgumentException("Unknown protocol: $name")
        }

        fun fromNameOrNull(name: String): IncomingProtocolType? {
            return entries.find { it.defaultName == name }
        }
    }
}

internal val IncomingProtocolType.serverProtocol: ServerProtocol
    get() = when (this) {
        IncomingProtocolType.IMAP -> ServerProtocol.Imap
        IncomingProtocolType.POP3 -> ServerProtocol.Pop3
    }

fun IncomingProtocolType.toDefaultPort(security: ConnectionSecurity): Long = serverProtocol.defaultPort(security)
