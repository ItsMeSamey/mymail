package app.smallthings.email.compat.autodiscovery.service

import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryRegistry
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryResult
import app.smallthings.email.compat.autodiscovery.api.AutoDiscoveryService
import app.smallthings.email.core.common.mail.EmailAddress

/**
 * Uses Email's Autoconfig mechanism to find mail server settings for a given email address.
 */
class RealAutoDiscoveryService(
    private val autoDiscoveryRegistry: AutoDiscoveryRegistry,
) : AutoDiscoveryService {

    override suspend fun discover(email: EmailAddress): AutoDiscoveryResult {
        val runner = PriorityParallelRunner(
            runnables = autoDiscoveryRegistry.getAutoDiscoveries().flatMap { it.initDiscovery(email) },
        )
        return runner.run()
    }
}
