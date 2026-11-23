package app.smallthings.email.compat.feature.account.server.certificate.domain

import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.FormattedServerCertificateError
import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.ServerCertificateError
import java.security.cert.X509Certificate

interface ServerCertificateDomainContract {

    interface ServerCertificateErrorRepository {
        fun getCertificateError(): ServerCertificateError?

        fun setCertificateError(serverCertificateError: ServerCertificateError)

        fun clearCertificateError()
    }

    interface UseCase {
        fun interface AddServerCertificateException {
            suspend fun addCertificate(hostname: String, port: Int, certificate: X509Certificate?)
        }

        fun interface FormatServerCertificateError {
            operator fun invoke(serverCertificateError: ServerCertificateError): FormattedServerCertificateError
        }
    }
}
