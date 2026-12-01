package app.smallthings.email.compat.feature.account.common.domain.entity

enum class OutgoingProtocolType(
    val defaultName: String,
    val defaultConnectionSecurity: ConnectionSecurity,
) {
    SMTP("smtp", ConnectionSecurity.TLS),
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
