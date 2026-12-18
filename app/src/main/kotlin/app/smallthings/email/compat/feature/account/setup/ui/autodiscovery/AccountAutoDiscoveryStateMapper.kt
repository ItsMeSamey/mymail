package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.setup.domain.toServerSettings

internal fun AccountAutoDiscoveryContract.State.toAccountState(): AccountState {
    return AccountState(
        emailAddress = emailAddress.value,
        incomingServerSettings = autoDiscoverySettings?.incomingServerSettings?.toServerSettings(password.value),
        outgoingServerSettings = autoDiscoverySettings?.outgoingServerSettings?.toServerSettings(password.value),
        authorizationState = authorizationState,
        displayOptions = null,
        syncOptions = null,
    )
}
