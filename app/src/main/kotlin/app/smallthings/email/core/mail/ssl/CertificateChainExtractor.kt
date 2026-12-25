package app.smallthings.email.legacy.mail.ssl

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.mail.CertificateChainException
import java.io.File
import java.io.IOException
import java.net.Socket
import java.security.KeyManagementException
import java.security.NoSuchAlgorithmException
import java.security.cert.X509Certificate

/**
 * Checks if an exception chain contains a [CertificateChainException] and if so, extracts the certificate chain from it
 */
object CertificateChainExtractor {
    @JvmStatic
    fun extract(throwable: Throwable): List<X509Certificate>? {
        return findCertificateChainException(throwable)?.certChain?.toList()
    }

    private tailrec fun findCertificateChainException(throwable: Throwable): CertificateChainException? {
        val cause = throwable.cause
        return when {
            throwable is CertificateChainException -> throwable
            cause == null -> null
            else -> findCertificateChainException(cause)
        }
    }
}

fun interface KeyStoreDirectoryProvider {
    fun getDirectory(): File
}

interface TrustedSocketFactory {
    @Throws(
        NoSuchAlgorithmException::class,
        KeyManagementException::class,
        MessagingException::class,
        IOException::class,
    )
    fun createSocket(socket: Socket?, host: String, port: Int, clientCertificateAlias: String?): Socket
}
