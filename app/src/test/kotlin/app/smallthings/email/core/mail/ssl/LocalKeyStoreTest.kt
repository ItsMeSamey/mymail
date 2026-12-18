package app.smallthings.email.legacy.mail.ssl

import app.smallthings.email.legacy.logging.Log
import assertk.assertThat
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class LocalKeyStoreTest {
    private val host = "mail.domain.example"
    private val port = 587

    private val tempDirectory = Files.createTempDirectory("KeyStore").toFile()
    private val localKeyStore = LocalKeyStore(directoryProvider = { tempDirectory })

    @Before
    fun setUp() {
        Log.logger = TestLogger()
    }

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

    @Test
    fun `failed replacement preserves both live and persisted certificates until retry`() {
        val original = readCertificate(host)
        val replacement = readCertificate("mail.another-domain.example")
        val file = File(tempDirectory, "KeyStore_v1.bks")
        localKeyStore.addCertificate(host, port, original)
        localKeyStore.addCertificate("other.example", port, original)
        val originalBytes = file.readBytes()
        var failWrite = true
        val subject = LocalKeyStore({ tempDirectory }) { store, output ->
            if (failWrite) {
                output.write(byteArrayOf(1, 2, 3))
                throw IOException("Synthetic partial write")
            }
            store.store(output, charArrayOf())
            output.close()
        }
        assertThat(subject.isValidCertificate(original, host, port)).isTrue()

        assertThrows(CertificateException::class.java) { subject.addCertificate(host, port, replacement) }

        assertArrayEquals(originalBytes, file.readBytes())
        assertThat(subject.isValidCertificate(original, host, port)).isTrue()
        assertThat(subject.isValidCertificate(replacement, host, port)).isFalse()
        val reopened = LocalKeyStore { tempDirectory }
        assertThat(reopened.isValidCertificate(original, host, port)).isTrue()
        assertThat(reopened.isValidCertificate(original, "other.example", port)).isTrue()
        assertEquals(listOf(file), tempDirectory.listFiles()!!.toList())

        failWrite = false
        subject.addCertificate(host, port, replacement)
        assertThat(subject.isValidCertificate(replacement, host, port)).isTrue()
        val afterRetry = LocalKeyStore { tempDirectory }
        assertThat(afterRetry.isValidCertificate(replacement, host, port)).isTrue()
        assertThat(afterRetry.isValidCertificate(original, "other.example", port)).isTrue()
    }

    @Test
    fun `failed deletion retains the previous file and live trust`() {
        val certificate = readCertificate(host)
        localKeyStore.addCertificate(host, port, certificate)
        val file = File(tempDirectory, "KeyStore_v1.bks")
        val original = file.readBytes()
        val subject = LocalKeyStore({ tempDirectory }) { _, output ->
            output.write(42)
            throw IOException("Synthetic partial write")
        }
        assertThat(subject.isValidCertificate(certificate, host, port)).isTrue()

        subject.deleteCertificate(host, port)

        assertArrayEquals(original, file.readBytes())
        assertEquals(listOf(file), tempDirectory.listFiles()!!.toList())
        assertThat(subject.isValidCertificate(certificate, host, port)).isTrue()
        assertThat(LocalKeyStore { tempDirectory }.isValidCertificate(certificate, host, port)).isTrue()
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
