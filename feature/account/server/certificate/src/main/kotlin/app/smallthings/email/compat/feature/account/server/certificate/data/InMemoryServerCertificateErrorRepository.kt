package app.smallthings.email.compat.feature.account.server.certificate.data

import app.smallthings.email.compat.feature.account.server.certificate.domain.ServerCertificateDomainContract
import app.smallthings.email.compat.feature.account.server.certificate.domain.entity.ServerCertificateError

class InMemoryServerCertificateErrorRepository(
    private var serverCertificateError: ServerCertificateError? = null,
) : ServerCertificateDomainContract.ServerCertificateErrorRepository {

    override fun getCertificateError(): ServerCertificateError? {
        return serverCertificateError
    }

    override fun setCertificateError(serverCertificateError: ServerCertificateError) {
        this.serverCertificateError = serverCertificateError
    }

    override fun clearCertificateError() {
        serverCertificateError = null
    }
}
