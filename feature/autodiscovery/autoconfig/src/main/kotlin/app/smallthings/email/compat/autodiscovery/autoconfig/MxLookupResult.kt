package app.smallthings.email.compat.autodiscovery.autoconfig

import app.smallthings.email.core.common.net.Domain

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
