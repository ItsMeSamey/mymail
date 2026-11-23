package app.smallthings.email.compat.feature.account.setup.domain.entity

import app.smallthings.email.compat.feature.account.common.domain.entity.ConnectionSecurity

internal typealias AutoDiscoveryConnectionSecurity = app.smallthings.email.compat.autodiscovery.api.ConnectionSecurity

internal fun AutoDiscoveryConnectionSecurity.toConnectionSecurity(): ConnectionSecurity {
    return when (this) {
        AutoDiscoveryConnectionSecurity.StartTLS -> ConnectionSecurity.StartTLS
        AutoDiscoveryConnectionSecurity.TLS -> ConnectionSecurity.TLS
    }
}
