package app.smallthings.email.core.common.provider

/**
 * Provides the application name.
 */
interface AppNameProvider {
    val appName: String
}

/**
 * Provides the application version.
 */
interface AppVersionProvider {
    fun getVersionNumber(): String
}

/**
 * Provides the brand name, e.g. Email.
 */
interface BrandNameProvider {
    val brandName: String
}
