package app.smallthings.email.core.common.oauth

fun interface OAuthConfigurationProvider {
    fun getConfiguration(hostname: String): OAuthConfiguration?
}
