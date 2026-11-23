package app.smallthings.email.core.common.provider
/**
 * Provides the application version.
 */
interface AppVersionProvider {
    fun getVersionNumber(): String
}
