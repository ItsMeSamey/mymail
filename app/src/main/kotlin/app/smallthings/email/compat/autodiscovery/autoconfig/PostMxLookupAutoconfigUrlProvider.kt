package app.smallthings.email.compat.autodiscovery.autoconfig

import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.api.IncomingServerSettings
import app.smallthings.email.compat.autodiscovery.api.OutgoingServerSettings
import app.smallthings.email.core.common.mail.EmailAddress
import app.smallthings.email.core.common.net.Domain
import app.smallthings.email.core.common.net.toDomain
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

internal class PostMxLookupAutoconfigUrlProvider(
    private val ispDbUrlProvider: AutoconfigUrlProvider,
    private val config: AutoconfigUrlConfig,
) : AutoconfigUrlProvider {
    override fun getAutoconfigUrls(domain: Domain, email: EmailAddress?): List<HttpUrl> {
        return buildList {
            add(createProviderUrl(domain, email))
            addAll(ispDbUrlProvider.getAutoconfigUrls(domain, email))
        }
    }

    private fun createProviderUrl(domain: Domain, email: EmailAddress?): HttpUrl {
        // After an MX lookup only the following provider URL is checked:
        // https://autoconfig.{domain}/mail/config-v1.1.xml?emailaddress={email}
        return HttpUrl.Builder()
            .scheme("https")
            .host("autoconfig.${domain.value}")
            .addEncodedPathSegments("mail/config-v1.1.xml")
            .apply {
                if (email != null && config.includeEmailAddress) {
                    addQueryParameter("emailaddress", email.address)
                }
            }
            .build()
    }
}

internal fun createPostMxLookupAutoconfigUrlProvider(config: AutoconfigUrlConfig): AutoconfigUrlProvider {
    return PostMxLookupAutoconfigUrlProvider(
        ispDbUrlProvider = IspDbAutoconfigUrlProvider(),
        config = config,
    )
}

/**
 * Fetches and parses Autoconfig settings.
 */
internal interface AutoconfigFetcher {
    suspend fun fetchAutoconfig(autoconfigUrl: HttpUrl, email: EmailAddress): AutoDiscoveryResult
}

/**
 * Parser for Email's Autoconfig file format.
 *
 * See [https://github.com/thunderbird/autoconfig](https://github.com/thunderbird/autoconfig)
 */
internal interface AutoconfigParser {
    fun parseSettings(inputStream: InputStream, email: EmailAddress): AutoconfigParserResult
}

class AutoconfigParserException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Result type for [AutoconfigParser].
 */
internal sealed interface AutoconfigParserResult {
    /**
     * Server settings extracted from the Autoconfig XML.
     */
    data class Settings(
        val incomingServerSettings: List<IncomingServerSettings>,
        val outgoingServerSettings: List<OutgoingServerSettings>,
    ) : AutoconfigParserResult {
        init {
            require(incomingServerSettings.isNotEmpty())
            require(outgoingServerSettings.isNotEmpty())
        }
    }

    /**
     * Server settings couldn't be extracted.
     */
    data class ParserError(val error: AutoconfigParserException) : AutoconfigParserResult
}

internal interface AutoconfigUrlProvider {
    fun getAutoconfigUrls(domain: Domain, email: EmailAddress? = null): List<HttpUrl>
}

/**
 * Extract the base domain from a host name.
 *
 * An implementation needs to respect the [Public Suffix List](https://publicsuffix.org/).
 */
internal interface BaseDomainExtractor {
    fun extractBaseDomain(domain: Domain): Domain
}

/**
 * Result type for [HttpFetcher].
 */
internal sealed interface HttpFetchResult {
    /**
     * The HTTP request returned a success response.
     *
     * @param inputStream Contains the response body.
     * @param isTrusted `true` iff all associated requests were using HTTPS with a trusted certificate.
     */
    data class SuccessResponse(
        val inputStream: InputStream,
        val isTrusted: Boolean,
    ) : HttpFetchResult

    /**
     * The server returned an error response.
     *
     * @param code The HTTP status code.
     */
    data class ErrorResponse(val code: Int) : HttpFetchResult
}

internal interface HttpFetcher {
    suspend fun fetch(url: HttpUrl): HttpFetchResult
}

internal class IspDbAutoconfigUrlProvider : AutoconfigUrlProvider {
    override fun getAutoconfigUrls(domain: Domain, email: EmailAddress?): List<HttpUrl> {
        return listOf(createIspDbUrl(domain))
    }

    private fun createIspDbUrl(domain: Domain): HttpUrl {
        // https://autoconfig.thunderbird.net/v1.1/{domain}
        return "https://autoconfig.thunderbird.net/v1.1/".toHttpUrl()
            .newBuilder()
            .addPathSegment(domain.value)
            .build()
    }
}

/**
 * Result for [MxResolver].
 *
 * @param mxNames The hostnames from the MX records.
 * @param isTrusted `true` iff the results were properly signed (DNSSEC) or were retrieved using a secure channel.
 */
data class MxLookupResult(
    val mxNames: List<Domain>,
    val isTrusted: Boolean,
)

/**
 * Look up MX records for a domain.
 */
internal interface MxResolver {
    fun lookup(domain: Domain): MxLookupResult
}

internal class OkHttpBaseDomainExtractor : BaseDomainExtractor {
    override fun extractBaseDomain(domain: Domain): Domain {
        return domain.value.toHttpUrlOrNull().topPrivateDomain()?.toDomain() ?: domain
    }

    private fun String.toHttpUrlOrNull(): HttpUrl {
        return HttpUrl.Builder()
            .scheme("https")
            .host(this)
            .build()
    }
}

internal class ProviderAutoconfigUrlProvider(private val config: AutoconfigUrlConfig) : AutoconfigUrlProvider {
    override fun getAutoconfigUrls(domain: Domain, email: EmailAddress?): List<HttpUrl> {
        return buildList {
            add(createProviderUrl(domain, email, useHttps = true))
            add(createDomainUrl(domain, email, useHttps = true))

            if (!config.httpsOnly) {
                add(createProviderUrl(domain, email, useHttps = false))
                add(createDomainUrl(domain, email, useHttps = false))
            }
        }
    }

    private fun createProviderUrl(domain: Domain, email: EmailAddress?, useHttps: Boolean): HttpUrl {
        // https://autoconfig.{domain}/mail/config-v1.1.xml?emailaddress={email}
        // http://autoconfig.{domain}/mail/config-v1.1.xml?emailaddress={email}
        return HttpUrl.Builder()
            .scheme(if (useHttps) "https" else "http")
            .host("autoconfig.${domain.value}")
            .addEncodedPathSegments("mail/config-v1.1.xml")
            .apply {
                if (email != null && config.includeEmailAddress) {
                    addQueryParameter("emailaddress", email.address)
                }
            }
            .build()
    }

    private fun createDomainUrl(domain: Domain, email: EmailAddress?, useHttps: Boolean): HttpUrl {
        // https://{domain}/.well-known/autoconfig/mail/config-v1.1.xml?emailaddress={email}
        // http://{domain}/.well-known/autoconfig/mail/config-v1.1.xml?emailaddress={email}
        return HttpUrl.Builder()
            .scheme(if (useHttps) "https" else "http")
            .host(domain.value)
            .addEncodedPathSegments(".well-known/autoconfig/mail/config-v1.1.xml")
            .apply {
                if (email != null && config.includeEmailAddress) {
                    addQueryParameter("emailaddress", email.address)
                }
            }
            .build()
    }
}

data class AutoconfigUrlConfig(
    val httpsOnly: Boolean,
    val includeEmailAddress: Boolean,
)

internal class RealSubDomainExtractor(private val baseDomainExtractor: BaseDomainExtractor) : SubDomainExtractor {
    @Suppress("ReturnCount")
    override fun extractSubDomain(domain: Domain): Domain? {
        val baseDomain = baseDomainExtractor.extractBaseDomain(domain)
        if (baseDomain == domain) {
            // The domain doesn't have a sub domain.
            return null
        }

        val baseDomainString = baseDomain.value
        val domainPrefix = domain.value.removeSuffix(".$baseDomainString")
        val index = domainPrefix.indexOf('.')
        if (index == -1) {
            // The prefix is the sub domain. When we remove it only the base domain remains.
            return baseDomain
        }

        val prefixWithoutFirstLabel = domainPrefix.substring(index + 1)
        return "$prefixWithoutFirstLabel.$baseDomainString".toDomain()
    }
}

/**
 * Extract the sub domain from a host name.
 *
 * An implementation needs to respect the [Public Suffix List](https://publicsuffix.org/).
 */
internal interface SubDomainExtractor {
    fun extractSubDomain(domain: Domain): Domain?
}

internal class SuspendableAutoconfigParser(private val autoconfigParser: AutoconfigParser) {
    suspend fun parseSettings(inputStream: InputStream, email: EmailAddress): AutoconfigParserResult {
        return runInterruptible(Dispatchers.IO) {
            autoconfigParser.parseSettings(inputStream, email)
        }
    }
}

internal class SuspendableMxResolver(private val mxResolver: MxResolver) {
    suspend fun lookup(domain: Domain): MxLookupResult {
        return runInterruptible(Dispatchers.IO) {
            mxResolver.lookup(domain)
        }
    }
}
