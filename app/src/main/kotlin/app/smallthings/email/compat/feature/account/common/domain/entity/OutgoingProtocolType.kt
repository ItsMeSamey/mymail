package app.smallthings.email.compat.feature.account.common.domain.entity

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.legacy.mail.ConnectionSecurity

enum class OutgoingProtocolType(
    val defaultName: String,
    val defaultConnectionSecurity: ConnectionSecurity,
) {
    SMTP("smtp", ConnectionSecurity.SSL_TLS_REQUIRED),
    ;

    companion object {
        val DEFAULT = SMTP

        fun all(): List<OutgoingProtocolType> = entries

        fun fromNameOrNull(name: String): OutgoingProtocolType? {
            return entries.find { it.defaultName == name }
        }
    }
}

fun OutgoingProtocolType.toDefaultPort(connectionSecurity: ConnectionSecurity): Long {
    return when (this) {
        OutgoingProtocolType.SMTP -> connectionSecurity.toSmtpDefaultPort()
    }
}

fun ConnectionSecurity.toSmtpDefaultPort(): Long = ServerProtocol.Smtp.defaultPort(this)
