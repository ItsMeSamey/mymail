package app.smallthings.email.compat.autodiscovery.autoconfig

import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult.NoUsableSettingsFound
import app.smallthings.email.compat.autodiscovery.autoconfig.MockAutoconfigFetcher.Companion.RESULT_ONE
import app.smallthings.email.core.common.mail.toUserEmailAddress
import app.smallthings.email.core.common.net.Domain
import app.smallthings.email.core.common.net.toDomain
import assertk.all
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.extracting
import assertk.assertions.hasSize
import assertk.assertions.index
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import kotlin.test.Ignore
import kotlin.test.Test
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttp
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

class MiniDnsMxResolverTest {
    private val resolver = MiniDnsMxResolver()

    @Test
    @Ignore("Requires internet")
    fun `MX lookup for known domain`() {
        val domain = "email.net".toDomain()

        val result = resolver.lookup(domain)

        assertThat(result.mxNames).extracting { it.value }.all {
            index(0).isEqualTo("aspmx.l.google.com")
            containsExactlyInAnyOrder(
                "aspmx.l.google.com",
                "alt1.aspmx.l.google.com",
                "alt2.aspmx.l.google.com",
                "alt4.aspmx.l.google.com",
                "alt3.aspmx.l.google.com",
            )
        }
    }

    @Test
    @Ignore("Requires internet")
    fun `MX lookup for known domain using DNSSEC`() {
        val domain = "posteo.de".toDomain()

        val result = resolver.lookup(domain)

        assertThat(result.isTrusted).isTrue()
    }

    @Test
    @Ignore("Requires internet")
    fun `MX lookup for non-existent domain`() {
        val domain = "test.invalid".toDomain()

        val result = resolver.lookup(domain)

        assertThat(result.mxNames).isEmpty()
        assertThat(result.isTrusted).isFalse()
    }
}

@RunWith(RobolectricTestRunner::class)
class MxLookupAutoconfigDiscoveryTest {
    private val mxResolver = MockMxResolver()
    private val baseDomainExtractor = OkHttpBaseDomainExtractor()
    private val urlProvider = createPostMxLookupAutoconfigUrlProvider(
        AutoconfigUrlConfig(
            httpsOnly = true,
            includeEmailAddress = true,
        ),
    )
    private val autoconfigFetcher = MockAutoconfigFetcher()
    private val discovery = MxLookupAutoconfigDiscovery(
        mxResolver = SuspendableMxResolver(mxResolver),
        baseDomainExtractor = baseDomainExtractor,
        subDomainExtractor = RealSubDomainExtractor(baseDomainExtractor),
        urlProvider = urlProvider,
        autoconfigFetcher = autoconfigFetcher,
    )

    @Before
    fun initializePublicSuffixDatabase() {
        OkHttp.initialize(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun `result from email provider should be used if available`() = runTest {
        val emailAddress = "user@company.example".toUserEmailAddress()
        mxResolver.addResult("mx.emailprovider.example".toDomain())
        autoconfigFetcher.apply {
            addResult(RESULT_ONE)
        }

        val autoDiscoveryRunnables = discovery.initDiscovery(emailAddress)

        assertThat(autoDiscoveryRunnables).hasSize(1)
        assertThat(mxResolver.callCount).isEqualTo(0)
        assertThat(autoconfigFetcher.callCount).isEqualTo(0)

        val discoveryResult = autoDiscoveryRunnables.first().run()

        assertThat(autoconfigFetcher.urls).containsExactly(
            "https://autoconfig.emailprovider.example/mail/config-v1.1.xml?emailaddress=user%40company.example",
        )
        assertThat(discoveryResult).isEqualTo(RESULT_ONE)
    }

    @Test
    fun `result from ISPDB should be used if config is not available at email provider`() = runTest {
        val emailAddress = "user@company.example".toUserEmailAddress()
        mxResolver.addResult("mx.emailprovider.example".toDomain())
        autoconfigFetcher.apply {
            addResult(NoUsableSettingsFound)
            addResult(RESULT_ONE)
        }

        val autoDiscoveryRunnables = discovery.initDiscovery(emailAddress)

        assertThat(autoDiscoveryRunnables).hasSize(1)
        assertThat(mxResolver.callCount).isEqualTo(0)
        assertThat(autoconfigFetcher.callCount).isEqualTo(0)

        val discoveryResult = autoDiscoveryRunnables.first().run()

        assertThat(autoconfigFetcher.urls).containsExactly(
            "https://autoconfig.emailprovider.example/mail/config-v1.1.xml?emailaddress=user%40company.example",
            "https://autoconfig.thunderbird.net/v1.1/emailprovider.example",
        )
        assertThat(discoveryResult).isEqualTo(RESULT_ONE)
    }

    @Test
    fun `base domain and subdomain should be extracted from MX host if possible`() = runTest {
        val emailAddress = "user@company.example".toUserEmailAddress()
        mxResolver.addResult("mx.something.emailprovider.example".toDomain())
        autoconfigFetcher.apply {
            addResult(NoUsableSettingsFound)
            addResult(NoUsableSettingsFound)
            addResult(NoUsableSettingsFound)
            addResult(NoUsableSettingsFound)
        }

        val autoDiscoveryRunnables = discovery.initDiscovery(emailAddress)
        val discoveryResult = autoDiscoveryRunnables.first().run()

        assertThat(autoconfigFetcher.urls).containsExactly(
            "https://autoconfig.something.emailprovider.example/mail/config-v1.1.xml" +
                "?emailaddress=user%40company.example",
            "https://autoconfig.thunderbird.net/v1.1/something.emailprovider.example",
            "https://autoconfig.emailprovider.example/mail/config-v1.1.xml?emailaddress=user%40company.example",
            "https://autoconfig.thunderbird.net/v1.1/emailprovider.example",
        )
        assertThat(discoveryResult).isEqualTo(NoUsableSettingsFound)
    }

    @Test
    fun `skip Autoconfig lookup when MX lookup does not return a result`() = runTest {
        val emailAddress = "user@company.example".toUserEmailAddress()
        mxResolver.addResult(emptyList())

        val autoDiscoveryRunnables = discovery.initDiscovery(emailAddress)
        val discoveryResult = autoDiscoveryRunnables.first().run()

        assertThat(mxResolver.callCount).isEqualTo(1)
        assertThat(autoconfigFetcher.callCount).isEqualTo(0)
        assertThat(discoveryResult).isEqualTo(NoUsableSettingsFound)
    }

    @Test
    fun `skip Autoconfig lookup when base domain of MX record is email domain`() = runTest {
        val emailAddress = "user@company.example".toUserEmailAddress()
        mxResolver.addResult("mx.company.example".toDomain())

        val autoDiscoveryRunnables = discovery.initDiscovery(emailAddress)
        val discoveryResult = autoDiscoveryRunnables.first().run()

        assertThat(mxResolver.callCount).isEqualTo(1)
        assertThat(autoconfigFetcher.callCount).isEqualTo(0)
        assertThat(discoveryResult).isEqualTo(NoUsableSettingsFound)
    }

    @Test
    fun `isTrusted should be false when MxLookupResult_isTrusted is false`() = runTest {
        val emailAddress = "user@company.example".toUserEmailAddress()
        mxResolver.addResult("mx.emailprovider.example".toDomain(), isTrusted = false)
        autoconfigFetcher.addResult(RESULT_ONE.copy(isTrusted = true))

        val autoDiscoveryRunnables = discovery.initDiscovery(emailAddress)
        val discoveryResult = autoDiscoveryRunnables.first().run()

        assertThat(discoveryResult).isEqualTo(RESULT_ONE.copy(isTrusted = false))
    }

    @Test
    fun `isTrusted should be false when AutoDiscoveryResult_isTrusted from AutoconfigFetcher is false`() = runTest {
        val emailAddress = "user@company.example".toUserEmailAddress()
        mxResolver.addResult("mx.emailprovider.example".toDomain(), isTrusted = true)
        autoconfigFetcher.addResult(RESULT_ONE.copy(isTrusted = false))

        val autoDiscoveryRunnables = discovery.initDiscovery(emailAddress)
        val discoveryResult = autoDiscoveryRunnables.first().run()

        assertThat(discoveryResult).isEqualTo(RESULT_ONE.copy(isTrusted = false))
    }
}

class RealSubDomainExtractorTest {
    private val testBaseDomainExtractor = TestBaseDomainExtractor(baseDomain = "domain.example")
    private val baseSubDomainExtractor = RealSubDomainExtractor(testBaseDomainExtractor)

    @Test
    fun `input has one more label than the base domain`() {
        val domain = "subdomain.domain.example".toDomain()

        val result = baseSubDomainExtractor.extractSubDomain(domain)

        assertThat(result).isEqualTo("domain.example".toDomain())
    }

    @Test
    fun `input has two more labels than the base domain`() {
        val domain = "more.subdomain.domain.example".toDomain()

        val result = baseSubDomainExtractor.extractSubDomain(domain)

        assertThat(result).isEqualTo("subdomain.domain.example".toDomain())
    }

    @Test
    fun `input has three more labels than the base domain`() {
        val domain = "three.two.one.domain.example".toDomain()

        val result = baseSubDomainExtractor.extractSubDomain(domain)

        assertThat(result).isEqualTo("two.one.domain.example".toDomain())
    }

    @Test
    fun `no sub domain available`() {
        val domain = "domain.example".toDomain()

        val result = baseSubDomainExtractor.extractSubDomain(domain)

        assertThat(result).isNull()
    }

    @Test
    fun `input has one more label than the base domain with public suffix`() {
        val domain = "subdomain.example.co.uk".toDomain()
        testBaseDomainExtractor.baseDomain = "example.co.uk"

        val result = baseSubDomainExtractor.extractSubDomain(domain)

        assertThat(result).isEqualTo("example.co.uk".toDomain())
    }

    @Test
    fun `input has two more labels than the base domain with public suffix`() {
        val domain = "more.subdomain.example.co.uk".toDomain()
        testBaseDomainExtractor.baseDomain = "example.co.uk"

        val result = baseSubDomainExtractor.extractSubDomain(domain)

        assertThat(result).isEqualTo("subdomain.example.co.uk".toDomain())
    }

    @Test
    fun `input has three more labels than the base domain with public suffix`() {
        val domain = "three.two.one.example.co.uk".toDomain()
        testBaseDomainExtractor.baseDomain = "example.co.uk"

        val result = baseSubDomainExtractor.extractSubDomain(domain)

        assertThat(result).isEqualTo("two.one.example.co.uk".toDomain())
    }

    @Test
    fun `no sub domain available with public suffix`() {
        val domain = "example.co.uk".toDomain()
        testBaseDomainExtractor.baseDomain = "example.co.uk"

        val result = baseSubDomainExtractor.extractSubDomain(domain)

        assertThat(result).isNull()
    }
}

private class TestBaseDomainExtractor(var baseDomain: String) : BaseDomainExtractor {
    override fun extractBaseDomain(domain: Domain): Domain {
        return Domain(baseDomain)
    }
}
