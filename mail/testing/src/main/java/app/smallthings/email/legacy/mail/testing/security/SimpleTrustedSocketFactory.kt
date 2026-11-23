package app.smallthings.email.legacy.mail.testing.security

import app.smallthings.email.legacy.mail.ClientCertificateError
import app.smallthings.email.legacy.mail.ClientCertificateException
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import java.net.Socket
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class SimpleTrustedSocketFactory(private val trustManager: X509TrustManager) : TrustedSocketFactory {
    private var clientCertificateError: ClientCertificateError? = null

    override fun createSocket(socket: Socket?, host: String, port: Int, clientCertificateAlias: String?): Socket {
        requireNotNull(socket)

        @Suppress("ThrowingExceptionsWithoutMessageOrCause")
        when (val error = clientCertificateError) {
            ClientCertificateError.RetrievalFailure -> throw ClientCertificateException(error, RuntimeException())
            ClientCertificateError.CertificateExpired -> throw ClientCertificateException(error, RuntimeException())
            null -> Unit
        }

        val trustManagers = arrayOf<TrustManager>(trustManager)

        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, trustManagers, null)
        }

        return sslContext.socketFactory.createSocket(
            socket,
            socket.inetAddress.hostAddress,
            socket.port,
            true,
        )
    }

    fun injectClientCertificateError(error: ClientCertificateError) {
        clientCertificateError = error
    }
}
