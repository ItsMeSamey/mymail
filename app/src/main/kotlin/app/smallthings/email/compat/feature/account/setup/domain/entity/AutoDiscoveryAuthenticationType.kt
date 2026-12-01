package app.smallthings.email.compat.feature.account.setup.domain.entity

import app.smallthings.email.compat.feature.account.common.domain.entity.AuthenticationType

typealias AutoDiscoveryAuthenticationType = app.smallthings.email.compat.autodiscovery.api.AuthenticationType

internal fun AutoDiscoveryAuthenticationType.toAuthenticationType(): AuthenticationType {
    return when (this) {
        AutoDiscoveryAuthenticationType.PasswordCleartext -> AuthenticationType.PasswordCleartext
        AutoDiscoveryAuthenticationType.PasswordEncrypted -> AuthenticationType.PasswordEncrypted
        AutoDiscoveryAuthenticationType.OAuth2 -> AuthenticationType.OAuth2
    }
}
