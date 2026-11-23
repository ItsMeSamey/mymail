package app.smallthings.email.compat.autodiscovery.autoconfig

import app.smallthings.email.core.common.mail.EmailAddress
import app.smallthings.email.core.common.net.Domain
import okhttp3.HttpUrl

internal interface AutoconfigUrlProvider {
    fun getAutoconfigUrls(domain: Domain, email: EmailAddress? = null): List<HttpUrl>
}
