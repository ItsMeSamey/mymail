package app.smallthings.email.android.auth

import app.smallthings.email.core.common.oauth.OAuthConfiguration
import app.smallthings.email.core.common.oauth.OAuthConfigurationFactory

/** Visual fixtures have no external OAuth registrations. Renderer fixtures inject inert state. */
class TbOAuthConfigurationFactory : OAuthConfigurationFactory {
    override fun createConfigurations(): Map<List<String>, OAuthConfiguration> = emptyMap()
}
