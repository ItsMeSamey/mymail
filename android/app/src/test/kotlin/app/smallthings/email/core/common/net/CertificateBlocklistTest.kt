package app.smallthings.email.core.common.net

import app.smallthings.email.core.common.net.tls.CertificateBlocklist
import app.smallthings.email.core.common.net.tls.CompromisedCertificateException
import assertk.assertAll
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.hasMessage
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import kotlin.jvm.java
import kotlinx.coroutines.test.runTest
import org.junit.Test

class CertificateBlocklistTest {

    @Test
    fun `safe certificate hash is not blocked`() = runTest {
        val certificateBlockList = CertificateBlocklist
        val hostCert = getGoodHostCertificate()
        assertAll { certificateBlockList.checkCertificateBlockList(arrayOf(hostCert)) }
    }

    @Test
    fun `known unsafe certificate hash is blocked`() = runTest {
        val certificateBlockList = CertificateBlocklist
        val badCert = getBadHostCertificate()
        assertFailure {
            certificateBlockList.checkCertificateBlockList(arrayOf(badCert))
        }.isInstanceOf<CompromisedCertificateException>()
    }

    @Test
    fun `known unsafe certificate hash is blocked in middle of chain`() = runTest {
        val certificateBlockList = CertificateBlocklist
        val goodCert = getGoodHostCertificate()
        val badCert = getBadHostCertificate()
        assertFailure {
            certificateBlockList.checkCertificateBlockList(arrayOf(goodCert, badCert, goodCert))
        }.isInstanceOf<CompromisedCertificateException>()
    }

    private fun getGoodHostCertificate(): X509Certificate {
        val certificateFactory = CertificateFactory.getInstance("X.509")
        CertificateBlocklistTest::class.java.getResourceAsStream("/certificates/goodHost.pem")!!.let { inputStream ->
            return certificateFactory.generateCertificate(inputStream) as X509Certificate
        }
    }

    private fun getBadHostCertificate(): X509Certificate {
        val certificateFactory = CertificateFactory.getInstance("X.509")
        CertificateBlocklistTest::class.java.getResourceAsStream(
            "/certificates/cve-2026-11943-bad-cert.pem",
        )!!.let { inputStream ->
            return certificateFactory.generateCertificate(inputStream) as X509Certificate
        }
    }
}

class DomainTest {
    @Test
    fun `valid domain`() {
        val domain = Domain("domain.example")

        assertThat(domain.value).isEqualTo("domain.example")
    }

    @Test
    fun `invalid domain should throw`() {
        assertFailure {
            Domain("invalid domain")
        }.isInstanceOf<IllegalArgumentException>()
            .hasMessage("Not a valid domain name: 'invalid domain'")
    }
}

class HostnameTest {
    @Test
    fun `valid domain`() {
        val hostname = Hostname("domain.example")

        assertThat(hostname.value).isEqualTo("domain.example")
    }

    @Test
    fun `valid IPv4`() {
        val hostname = Hostname("127.0.0.1")

        assertThat(hostname.value).isEqualTo("127.0.0.1")
    }

    @Test
    fun `valid IPv6`() {
        val hostname = Hostname("fc00::1")

        assertThat(hostname.value).isEqualTo("fc00::1")
    }

    @Test
    fun `invalid domain should throw`() {
        assertFailure {
            Hostname("invalid domain")
        }.isInstanceOf<IllegalArgumentException>()
            .hasMessage("Not a valid domain or IP: 'invalid domain'")
    }

    @Test
    fun `invalid IPv6 should throw`() {
        assertFailure {
            Hostname("fc00:1")
        }.isInstanceOf<IllegalArgumentException>()
            .hasMessage("Not a valid domain or IP: 'fc00:1'")
    }
}

class PortTest {
    @Test
    fun `valid port number`() {
        val port = Port(993)

        assertThat(port.value).isEqualTo(993)
    }

    @Test
    fun `negative port number should throw`() {
        assertFailure {
            Port(-1)
        }.isInstanceOf<IllegalArgumentException>()
            .hasMessage("Not a valid port number: -1")
    }

    @Test
    fun `port number exceeding valid range should throw`() {
        assertFailure {
            Port(65536)
        }.isInstanceOf<IllegalArgumentException>()
            .hasMessage("Not a valid port number: 65536")
    }
}
