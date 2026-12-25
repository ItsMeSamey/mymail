package app.smallthings.email.compat.autodiscovery.autoconfig

import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.compat.autodiscovery.api.AuthenticationType.PasswordCleartext
import app.smallthings.email.compat.autodiscovery.api.AuthenticationType.PasswordEncrypted
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.api.ConnectionSecurity.StartTLS
import app.smallthings.email.compat.autodiscovery.api.ConnectionSecurity.TLS
import app.smallthings.email.compat.autodiscovery.api.ImapServerSettings
import app.smallthings.email.compat.autodiscovery.api.SmtpServerSettings
import app.smallthings.email.core.common.mail.EmailAddress
import app.smallthings.email.core.common.mail.toEmailAddressOrThrow
import app.smallthings.email.core.common.mail.toUserEmailAddress
import app.smallthings.email.core.common.net.Domain
import app.smallthings.email.core.common.net.toDomain
import app.smallthings.email.core.common.net.toHostname
import app.smallthings.email.core.common.net.toPort
import assertk.all
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.extracting
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.prop
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import kotlinx.coroutines.test.runTest
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttp
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

class IspDbAutoconfigUrlProviderTest {
    private val urlProvider = IspDbAutoconfigUrlProvider()

    @Test
    fun `getAutoconfigUrls with ASCII email address`() {
        val domain = "domain.example".toDomain()

        val autoconfigUrls = urlProvider.getAutoconfigUrls(domain)

        assertThat(autoconfigUrls).extracting { it.toString() }.containsExactly(
            "https://autoconfig.thunderbird.net/v1.1/domain.example",
        )
    }
}

internal class MockAutoconfigFetcher : AutoconfigFetcher {
    val callArguments = mutableListOf<Pair<HttpUrl, EmailAddress>>()

    val callCount: Int
        get() = callArguments.size

    val urls: List<String>
        get() = callArguments.map { (url, _) -> url.toString() }

    private val results = mutableListOf<AutoDiscoveryResult>()

    fun addResult(discoveryResult: AutoDiscoveryResult) {
        results.add(discoveryResult)
    }

    override suspend fun fetchAutoconfig(autoconfigUrl: HttpUrl, email: EmailAddress): AutoDiscoveryResult {
        callArguments.add(autoconfigUrl to email)

        check(results.isNotEmpty()) {
            "MockAutoconfigFetcher.fetchAutoconfig($autoconfigUrl) called but no result provided"
        }
        return results.removeAt(0)
    }

    companion object {
        val RESULT_ONE = AutoDiscoveryResult.Settings(
            incomingServerSettings = ImapServerSettings(
                hostname = "imap.domain.example".toHostname(),
                port = 993.toPort(),
                connectionSecurity = TLS,
                authenticationTypes = listOf(PasswordCleartext),
                username = "irrelevant@domain.example",
            ),
            outgoingServerSettings = SmtpServerSettings(
                hostname = "smtp.domain.example".toHostname(),
                port = 465.toPort(),
                connectionSecurity = TLS,
                authenticationTypes = listOf(PasswordCleartext),
                username = "irrelevant@domain.example",
            ),
            isTrusted = true,
            source = "result 1",
        )
        val RESULT_TWO = AutoDiscoveryResult.Settings(
            incomingServerSettings = ImapServerSettings(
                hostname = "imap.company.example".toHostname(),
                port = 143.toPort(),
                connectionSecurity = StartTLS,
                authenticationTypes = listOf(PasswordEncrypted),
                username = "irrelevant@company.example",
            ),
            outgoingServerSettings = SmtpServerSettings(
                hostname = "smtp.company.example".toHostname(),
                port = 587.toPort(),
                connectionSecurity = StartTLS,
                authenticationTypes = listOf(PasswordEncrypted),
                username = "irrelevant@company.example",
            ),
            isTrusted = true,
            source = "result 2",
        )
    }
}

internal class MockAutoconfigUrlProvider : AutoconfigUrlProvider {
    val callArguments = mutableListOf<Pair<Domain, EmailAddress?>>()

    val callCount: Int
        get() = callArguments.size

    private val results = mutableListOf<List<HttpUrl>>()

    fun addResult(urls: List<HttpUrl>) {
        results.add(urls)
    }

    override fun getAutoconfigUrls(domain: Domain, email: EmailAddress?): List<HttpUrl> {
        callArguments.add(domain to email)

        check(results.isNotEmpty()) { "getAutoconfigUrls($domain, $email) called but no result provided" }
        return results.removeAt(0)
    }
}

class MockMxResolver : MxResolver {
    val callArguments = mutableListOf<Domain>()

    val callCount: Int
        get() = callArguments.size

    private val results = mutableListOf<MxLookupResult>()

    fun addResult(domain: Domain, isTrusted: Boolean = true) {
        results.add(MxLookupResult(mxNames = listOf(domain), isTrusted = isTrusted))
    }

    fun addResult(domains: List<Domain>) {
        results.add(MxLookupResult(mxNames = domains, isTrusted = true))
    }

    override fun lookup(domain: Domain): MxLookupResult {
        callArguments.add(domain)

        check(results.isNotEmpty()) { "lookup($domain) called but no result provided" }
        return results.removeAt(0)
    }
}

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

class OkHttpFetcherTest {
    @Test
    fun shouldHandleNonexistentUrl() = runTest {
        val missingHostDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = throw UnknownHostException(hostname)
        }
        val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(missingHostDns).build()
        val fetcher = OkHttpFetcher(client)
        val nonExistentUrl =
            "https://autoconfig.domain.invalid/mail/config-v1.1.xml?emailaddress=test%40domain.example".toHttpUrl()

        assertFailure {
            fetcher.fetch(nonExistentUrl)
        }.isInstanceOf<UnknownHostException>()
    }

    @Test
    fun shouldHandleEmptyResponse() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("").setResponseCode(204))
            server.start()
            val fetcher = OkHttpFetcher(OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build())

            val result = fetcher.fetch(server.url("/empty/"))

            assertThat(result).isInstanceOf<HttpFetchResult.SuccessResponse>().all {
                prop(HttpFetchResult.SuccessResponse::inputStream).transform { it.available() }.isEqualTo(0)
            }
        }
    }
}

class PostMxLookupAutoconfigUrlProviderTest {
    @Test
    fun `getAutoconfigUrls with including email address`() {
        val urlProvider = createPostMxLookupAutoconfigUrlProvider(
            AutoconfigUrlConfig(httpsOnly = false, includeEmailAddress = true),
        )
        val domain = "domain.example".toDomain()
        val emailAddress = "test@domain.example".toEmailAddressOrThrow()

        val autoconfigUrls = urlProvider.getAutoconfigUrls(domain, emailAddress)

        assertThat(autoconfigUrls).extracting { it.toString() }.containsExactly(
            "https://autoconfig.domain.example/mail/config-v1.1.xml?emailaddress=test%40domain.example",
            "https://autoconfig.thunderbird.net/v1.1/domain.example",
        )
    }

    @Test
    fun `getAutoconfigUrls without including email address`() {
        val urlProvider = createPostMxLookupAutoconfigUrlProvider(
            AutoconfigUrlConfig(httpsOnly = false, includeEmailAddress = false),
        )
        val domain = "domain.example".toDomain()
        val emailAddress = "test@domain.example".toEmailAddressOrThrow()

        val autoconfigUrls = urlProvider.getAutoconfigUrls(domain, emailAddress)

        assertThat(autoconfigUrls).extracting { it.toString() }.containsExactly(
            "https://autoconfig.domain.example/mail/config-v1.1.xml",
            "https://autoconfig.thunderbird.net/v1.1/domain.example",
        )
    }
}

class ProviderAutoconfigUrlProviderTest {
    private val domain = "domain.example".toDomain()
    private val email = "test@domain.example".toUserEmailAddress()

    @Test
    fun `getAutoconfigUrls with http allowed and email address included`() {
        val urlProvider = ProviderAutoconfigUrlProvider(
            AutoconfigUrlConfig(httpsOnly = false, includeEmailAddress = true),
        )

        val autoconfigUrls = urlProvider.getAutoconfigUrls(domain, email)

        assertThat(autoconfigUrls.map { it.toString() }).containsExactly(
            "https://autoconfig.domain.example/mail/config-v1.1.xml?emailaddress=test%40domain.example",
            "https://domain.example/.well-known/autoconfig/mail/config-v1.1.xml?emailaddress=test%40domain.example",
            "http://autoconfig.domain.example/mail/config-v1.1.xml?emailaddress=test%40domain.example",
            "http://domain.example/.well-known/autoconfig/mail/config-v1.1.xml?emailaddress=test%40domain.example",
        )
    }

    @Test
    fun `getAutoconfigUrls with only https and email address included`() {
        val urlProvider = ProviderAutoconfigUrlProvider(
            AutoconfigUrlConfig(httpsOnly = true, includeEmailAddress = true),
        )

        val autoconfigUrls = urlProvider.getAutoconfigUrls(domain, email)

        assertThat(autoconfigUrls.map { it.toString() }).containsExactly(
            "https://autoconfig.domain.example/mail/config-v1.1.xml?emailaddress=test%40domain.example",
            "https://domain.example/.well-known/autoconfig/mail/config-v1.1.xml?emailaddress=test%40domain.example",
        )
    }

    @Test
    fun `getAutoconfigUrls with only https and email address not included`() {
        val urlProvider = ProviderAutoconfigUrlProvider(
            AutoconfigUrlConfig(httpsOnly = true, includeEmailAddress = false),
        )

        val autoconfigUrls = urlProvider.getAutoconfigUrls(domain, email)

        assertThat(autoconfigUrls.map { it.toString() }).containsExactly(
            "https://autoconfig.domain.example/mail/config-v1.1.xml",
            "https://domain.example/.well-known/autoconfig/mail/config-v1.1.xml",
        )
    }

    @Test
    fun `getAutoconfigUrls with http allowed and email address not included`() {
        val urlProvider = ProviderAutoconfigUrlProvider(
            AutoconfigUrlConfig(httpsOnly = false, includeEmailAddress = false),
        )

        val autoconfigUrls = urlProvider.getAutoconfigUrls(domain, email)

        assertThat(autoconfigUrls.map { it.toString() }).containsExactly(
            "https://autoconfig.domain.example/mail/config-v1.1.xml",
            "https://domain.example/.well-known/autoconfig/mail/config-v1.1.xml",
            "http://autoconfig.domain.example/mail/config-v1.1.xml",
            "http://domain.example/.well-known/autoconfig/mail/config-v1.1.xml",
        )
    }

    @Test
    fun `getAutoconfigUrls with http allowed and email address included, but none provided`() {
        val urlProvider = ProviderAutoconfigUrlProvider(
            AutoconfigUrlConfig(httpsOnly = false, includeEmailAddress = true),
        )

        val autoconfigUrls = urlProvider.getAutoconfigUrls(domain)

        assertThat(autoconfigUrls.map { it.toString() }).containsExactly(
            "https://autoconfig.domain.example/mail/config-v1.1.xml",
            "https://domain.example/.well-known/autoconfig/mail/config-v1.1.xml",
            "http://autoconfig.domain.example/mail/config-v1.1.xml",
            "http://domain.example/.well-known/autoconfig/mail/config-v1.1.xml",
        )
    }
}
