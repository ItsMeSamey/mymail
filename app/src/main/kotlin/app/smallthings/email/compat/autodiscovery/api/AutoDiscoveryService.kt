package app.smallthings.email.compat.autodiscovery.api

import app.smallthings.email.core.common.mail.EmailAddress

/**
 * Tries to find mail server settings for a given email address.
 */
interface AutoDiscoveryService {
    suspend fun discover(email: EmailAddress): AutoDiscoveryResult
}
