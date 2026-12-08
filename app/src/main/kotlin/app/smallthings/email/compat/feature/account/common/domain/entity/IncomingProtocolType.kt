package app.smallthings.email.compat.feature.account.common.domain.entity

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.legacy.mail.ConnectionSecurity

enum class IncomingProtocolType(
    val defaultName: String,
    val defaultConnectionSecurity: ConnectionSecurity,
) {
    IMAP("imap", ConnectionSecurity.SSL_TLS_REQUIRED),
    POP3("pop3", ConnectionSecurity.SSL_TLS_REQUIRED),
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

fun IncomingProtocolType.toDefaultPort(connectionSecurity: ConnectionSecurity): Long {
    return when (this) {
        IncomingProtocolType.IMAP -> connectionSecurity.toImapDefaultPort()
        IncomingProtocolType.POP3 -> connectionSecurity.toPop3DefaultPort()
    }
}

fun ConnectionSecurity.toImapDefaultPort(): Long = ServerProtocol.Imap.defaultPort(this)

fun ConnectionSecurity.toPop3DefaultPort(): Long = ServerProtocol.Pop3.defaultPort(this)
