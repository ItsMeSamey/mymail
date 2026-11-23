package app.smallthings.email.legacy.mail.ssl

import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class LocalKeyStoreTest {
    private val host = "mail.domain.example"
    private val port = 587

    private val tempDirectory = Files.createTempDirectory("KeyStore").toFile()
    private val localKeyStore = LocalKeyStore(directoryProvider = { tempDirectory })

    @After
    fun tearDown() {
        tempDirectory.deleteRecursively()
    }

    @Test
    fun `empty LocalKeyStore should not consider certificate valid`() {
        val certificate = readCertificate(host)

        val isCertificateValid = localKeyStore.isValidCertificate(certificate, host, port)

        assertThat(isCertificateValid).isFalse()
    }

    @Test
    fun `stored certificate should be considered valid`() {
        val certificate = readCertificate(host)
        localKeyStore.addCertificate(host, port, certificate)

        val isCertificateValid = localKeyStore.isValidCertificate(certificate, host, port)

        assertThat(isCertificateValid).isTrue()
    }

    @Test
    fun `host names must match`() {
        val certificate = readCertificate(host)
        localKeyStore.addCertificate(host, port, certificate)

        val isCertificateValid = localKeyStore.isValidCertificate(certificate, "evil.domain.example", port)

        assertThat(isCertificateValid).isFalse()
    }

    @Test
    fun `port numbers must match`() {
        val certificate = readCertificate(host)
        localKeyStore.addCertificate(host, port, certificate)

        val isCertificateValid = localKeyStore.isValidCertificate(certificate, host, 123)

        assertThat(isCertificateValid).isFalse()
    }

    @Test
    fun `different certificate should not be considered valid`() {
        val certificate = readCertificate(host)
        localKeyStore.addCertificate(host, port, certificate)
        val anotherCertificate = readCertificate("mail.another-domain.example")

        val isCertificateValid = localKeyStore.isValidCertificate(anotherCertificate, host, port)

        assertThat(isCertificateValid).isFalse()
    }

    @Test
    fun `deleted certificate shouldn't be considered valid`() {
        val certificate = readCertificate(host)
        localKeyStore.addCertificate(host, port, certificate)
        localKeyStore.deleteCertificate(host, port)

        val isCertificateValid = localKeyStore.isValidCertificate(certificate, host, port)

        assertThat(isCertificateValid).isFalse()
    }

    @Test
    fun `obsolete store remains untouched and never supplies trust`() {
        val certificate = readCertificate(host)
        val obsoleteFile = File(tempDirectory, "KeyStore.bks")
        writeCertificateStore(obsoleteFile, certificate)
        val originalBytes = obsoleteFile.readBytes()

        assertThat(localKeyStore.isValidCertificate(certificate, host, port)).isFalse()
        assertArrayEquals(originalBytes, obsoleteFile.readBytes())

        localKeyStore.addCertificate(host, port, certificate)
        assertThat(File(tempDirectory, "KeyStore_v1.bks").isFile).isTrue()
        val reopened = LocalKeyStore(directoryProvider = { tempDirectory })
        assertThat(reopened.isValidCertificate(certificate, host, port)).isTrue()
        assertArrayEquals(originalBytes, obsoleteFile.readBytes())
    }

    @Test
    fun `current store certificate is loaded without rewriting the store`() {
        val certificate = readCertificate(host)
        val currentFile = File(tempDirectory, "KeyStore_v1.bks")
        writeCertificateStore(currentFile, certificate)
        val originalBytes = currentFile.readBytes()

        assertThat(localKeyStore.isValidCertificate(certificate, host, port)).isTrue()

        assertArrayEquals(originalBytes, currentFile.readBytes())
    }

    private fun writeCertificateStore(file: File, certificate: X509Certificate) {
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, charArrayOf())
            setCertificateEntry("$host:$port", certificate)
        }
        file.outputStream().use { store.store(it, charArrayOf()) }
    }

    private fun readCertificate(name: String): X509Certificate {
        val certificateFactory = CertificateFactory.getInstance("X.509")
        LocalKeyStoreTest::class.java.getResourceAsStream("/certificates/$name.pem")!!.let { inputStream ->
            return certificateFactory.generateCertificate(inputStream) as X509Certificate
        }
    }
}
