package app.smallthings.email.compat.autodiscovery.autoconfig

import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.core.common.net.toDomain
import assertk.assertThat
import assertk.assertions.isEqualTo
import okhttp3.OkHttp
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OkHttpBaseDomainExtractorTest {
    private val baseDomainExtractor = OkHttpBaseDomainExtractor()

    @Before
    fun initializePublicSuffixDatabase() {
        OkHttp.initialize(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun `basic domain`() {
        val domain = "domain.example".toDomain()

        val result = baseDomainExtractor.extractBaseDomain(domain)

        assertThat(result).isEqualTo(domain)
    }

    @Test
    fun `basic subdomain`() {
        val domain = "subdomain.domain.example".toDomain()

        val result = baseDomainExtractor.extractBaseDomain(domain)

        assertThat(result).isEqualTo("domain.example".toDomain())
    }

    @Test
    fun `domain with public suffix`() {
        val domain = "example.co.uk".toDomain()

        val result = baseDomainExtractor.extractBaseDomain(domain)

        assertThat(result).isEqualTo(domain)
    }

    @Test
    fun `subdomain with public suffix`() {
        val domain = "subdomain.example.co.uk".toDomain()

        val result = baseDomainExtractor.extractBaseDomain(domain)

        assertThat(result).isEqualTo("example.co.uk".toDomain())
    }
}
