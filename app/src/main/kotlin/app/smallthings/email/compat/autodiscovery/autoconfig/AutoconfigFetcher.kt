package app.smallthings.email.compat.autodiscovery.autoconfig

import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.core.common.mail.EmailAddress
import okhttp3.HttpUrl

/**
 * Fetches and parses Autoconfig settings.
 */
internal interface AutoconfigFetcher {
    suspend fun fetchAutoconfig(autoconfigUrl: HttpUrl, email: EmailAddress): AutoDiscoveryResult
}
