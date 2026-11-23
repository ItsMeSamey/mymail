package app.smallthings.email.compat.feature.account.server.certificate.domain.usecase

import app.smallthings.email.compat.feature.account.server.certificate.domain.ServerCertificateDomainContract.UseCase
import app.smallthings.email.legacy.mail.ssl.LocalKeyStore
import java.security.cert.X509Certificate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class AddServerCertificateException(
    private val localKeyStore: LocalKeyStore,
    private val coroutineDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : UseCase.AddServerCertificateException {
    override suspend fun addCertificate(hostname: String, port: Int, certificate: X509Certificate?) {
        withContext(coroutineDispatcher) {
            localKeyStore.addCertificate(hostname, port, certificate)
        }
    }
}
