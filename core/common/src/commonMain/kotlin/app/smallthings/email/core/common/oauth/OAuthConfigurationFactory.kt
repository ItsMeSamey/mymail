package app.smallthings.email.core.common.oauth

fun interface OAuthConfigurationFactory {
    fun createConfigurations(): Map<List<String>, OAuthConfiguration>
}
