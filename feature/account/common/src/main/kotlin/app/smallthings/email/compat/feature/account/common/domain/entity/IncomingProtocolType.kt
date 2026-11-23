package app.smallthings.email.compat.feature.account.common.domain.entity

enum class IncomingProtocolType(
    val defaultName: String,
    val defaultConnectionSecurity: ConnectionSecurity,
) {
    IMAP("imap", ConnectionSecurity.TLS),
    POP3("pop3", ConnectionSecurity.TLS),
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
