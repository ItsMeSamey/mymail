package app.smallthings.email.legacy.mail.testing.security

import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.legacy.mail.CertificateChainException
import app.smallthings.email.legacy.mail.ClientCertificateError
import app.smallthings.email.legacy.mail.ClientCertificateException
import app.smallthings.email.legacy.mail.ssl.TrustedSocketFactory
import java.io.IOException
import java.net.Socket
import java.security.KeyManagementException
import java.security.KeyStore
import java.security.NoSuchAlgorithmException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

@Suppress("CustomX509TrustManager")
class FakeTrustManager : X509TrustManager {
    var shouldThrowException = false

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        if (shouldThrowException) {
            throw CertificateChainException("Test", chain, Exception("cause"))
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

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

object TestKeyStoreProvider {

    private const val KEYSTORE_PASSWORD = "password"
    private const val KEYSTORE_RESOURCE = "/keystore.jks"
    private const val SERVER_CERTIFICATE_ALIAS = "mockimapserver"

    val keyStore: KeyStore by lazy { loadKeyStore() }
    val password: CharArray by lazy { KEYSTORE_PASSWORD.toCharArray() }
    val serverCertificate: X509Certificate by lazy {
        keyStore.getCertificate(SERVER_CERTIFICATE_ALIAS) as X509Certificate
    }

    private fun loadKeyStore(): KeyStore {
        val keyStore = KeyStore.getInstance("JKS")
        val keyStoreInputStream = TestKeyStoreProvider::class.java.getResourceAsStream(KEYSTORE_RESOURCE)
        keyStoreInputStream.use { inputStream ->
            keyStore.load(inputStream, KEYSTORE_PASSWORD.toCharArray())
        }

        return keyStore
    }
}

/**
 * A test trusted socket factory that creates sockets that trust only a predefined server certificate
 */
object TestTrustedSocketFactory : TrustedSocketFactory {

    private val serverCertificate: X509Certificate by lazy {
        TestKeyStoreProvider.serverCertificate
    }

    @Throws(
        NoSuchAlgorithmException::class,
        KeyManagementException::class,
        MessagingException::class,
        IOException::class,
    )
    override fun createSocket(
        socket: Socket?,
        host: String,
        port: Int,
        clientCertificateAlias: String?,
    ): Socket {
        val trustManagers: Array<TrustManager> = arrayOf(VeryTrustingTrustManager(serverCertificate))

        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, trustManagers, null)
        }

        val sslSocketFactory = sslContext.socketFactory

        return if (socket == null) {
            sslSocketFactory.createSocket(host, port)
        } else {
            sslSocketFactory.createSocket(
                socket,
                socket.inetAddress.hostAddress,
                socket.port,
                true,
            )
        }
    }
}

/**
 * A very trusting trust manager that accepts all certificates. It is used in tests to accept all certificates.
 *
 * WARNING: This trust manager is very insecure and should never be used in production code!
 *
 * @param serverCertificate The server certificate to return as the accepted issuer.
 */
@Suppress("CustomX509TrustManager")
internal class VeryTrustingTrustManager(private val serverCertificate: X509Certificate?) : X509TrustManager {

    /**
     * Always trust the client certificate.
     */
    @Throws(CertificateException::class)
    override fun checkClientTrusted(chain: Array<X509Certificate?>?, authType: String?) = Unit

    /**
     * Always trust the server certificate.
     */
    @Throws(CertificateException::class)
    override fun checkServerTrusted(chain: Array<X509Certificate?>?, authType: String?) = Unit

    override fun getAcceptedIssuers(): Array<X509Certificate?> {
        return arrayOf<X509Certificate?>(serverCertificate)
    }
}
