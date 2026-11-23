package app.smallthings.email.compat.autodiscovery.autoconfig

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import app.smallthings.email.core.common.net.Domain

internal class SuspendableMxResolver(private val mxResolver: MxResolver) {
    suspend fun lookup(domain: Domain): MxLookupResult {
        return runInterruptible(Dispatchers.IO) {
            mxResolver.lookup(domain)
        }
    }
}
