package app.smallthings.email.compat.feature.account.common.domain.entity

import app.smallthings.email.compat.feature.account.server.settings.domain.ServerProtocol
import app.smallthings.email.compat.feature.account.common.domain.entity.ConnectionSecurity.None
import app.smallthings.email.compat.feature.account.common.domain.entity.ConnectionSecurity.StartTLS
import app.smallthings.email.compat.feature.account.common.domain.entity.ConnectionSecurity.TLS

enum class ConnectionSecurity {
    None,
    StartTLS,
    TLS,
    ;

    companion object {
        val DEFAULT = TLS
        fun all(): List<ConnectionSecurity> = entries
    }
}

fun ConnectionSecurity.toMailConnectionSecurity(): MailConnectionSecurity {
    return when (this) {
        None -> MailConnectionSecurity.NONE
        StartTLS -> MailConnectionSecurity.STARTTLS_REQUIRED
        TLS -> MailConnectionSecurity.SSL_TLS_REQUIRED
    }
}

fun MailConnectionSecurity.toConnectionSecurity(): ConnectionSecurity {
    return when (this) {
        MailConnectionSecurity.NONE -> None
        MailConnectionSecurity.STARTTLS_REQUIRED -> StartTLS
        MailConnectionSecurity.SSL_TLS_REQUIRED -> TLS
    }
}

fun ConnectionSecurity.toSmtpDefaultPort(): Long = ServerProtocol.Smtp.defaultPort(this)

fun ConnectionSecurity.toImapDefaultPort(): Long = ServerProtocol.Imap.defaultPort(this)

fun ConnectionSecurity.toPop3DefaultPort(): Long = ServerProtocol.Pop3.defaultPort(this)
