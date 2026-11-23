package app.smallthings.email.compat.core.android.common.test

import app.smallthings.email.core.common.oauth.OAuthConfigurationFactory
import org.koin.dsl.module

internal val externalModule = module {
    single<OAuthConfigurationFactory> {
        OAuthConfigurationFactory { emptyMap() }
    }
}
