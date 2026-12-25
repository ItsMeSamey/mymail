package app.smallthings.email.core.common.oauth

import kotlin.collections.iterator

internal class InMemoryOAuthConfigurationProvider(
    private val configurationFactory: OAuthConfigurationFactory,
) : OAuthConfigurationProvider {

    private val hostnameMapping: Map<String, OAuthConfiguration> = buildMap {
        for ((hostnames, configuration) in configurationFactory.createConfigurations()) {
            for (hostname in hostnames) {
                put(hostname.lowercase(), configuration)
            }
        }
    }

    override fun getConfiguration(hostname: String): OAuthConfiguration? {
        return hostnameMapping[hostname.lowercase()]
    }
}

data class OAuthConfiguration(
    val clientId: String,
    val scopes: List<String>,
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val redirectUri: String,
    val issuer: String = "",
)

fun interface OAuthConfigurationFactory {
    fun createConfigurations(): Map<List<String>, OAuthConfiguration>
}

fun interface OAuthConfigurationProvider {
    fun getConfiguration(hostname: String): OAuthConfiguration?
}
