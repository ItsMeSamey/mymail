package app.smallthings.email.compat.feature.account.server.certificate.domain.entity

data class FormattedServerCertificateError(
    val hostname: String,
    val serverCertificateProperties: ServerCertificateProperties,
)
