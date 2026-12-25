package app.smallthings.email.compat.feature.account.server.certificate.domain.entity

import java.security.cert.X509Certificate
import okio.ByteString

data class FormattedServerCertificateError(
    val hostname: String,
    val serverCertificateProperties: ServerCertificateProperties,
)

data class ServerCertificateError(
    val hostname: String,
    val port: Int,
    val certificateChain: List<X509Certificate>,
)

data class ServerCertificateProperties(
    val subjectAlternativeNames: List<String>,
    val notValidBefore: String,
    val notValidAfter: String,
    val subject: String,
    val issuer: String,
    val fingerprintSha1: ByteString,
    val fingerprintSha256: ByteString,
    val fingerprintSha512: ByteString,
)
