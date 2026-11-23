package app.smallthings.email.compat.autodiscovery.autoconfig

import app.smallthings.email.core.common.net.Domain

/**
 * Extract the sub domain from a host name.
 *
 * An implementation needs to respect the [Public Suffix List](https://publicsuffix.org/).
 */
internal interface SubDomainExtractor {
    fun extractSubDomain(domain: Domain): Domain?
}
