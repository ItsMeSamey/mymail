package app.smallthings.email.compat.autodiscovery.autoconfig

import app.smallthings.email.core.common.mail.EmailAddress
import app.smallthings.email.core.common.net.Domain
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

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
