package app.smallthings.email.compat.autodiscovery.autoconfig

import app.smallthings.email.core.common.net.Domain

/**
 * Look up MX records for a domain.
 */
internal interface MxResolver {
    fun lookup(domain: Domain): MxLookupResult
}
