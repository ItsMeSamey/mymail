package app.smallthings.email.compat.feature.account.server.validation.ui

import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState

internal fun AccountState.toServerValidationState(isIncomingValidation: Boolean): ServerValidationContract.State {
    return ServerValidationContract.State(
        emailAddress = emailAddress,
        serverSettings = if (isIncomingValidation) incomingServerSettings else outgoingServerSettings,
        isLoading = false,
        isSuccess = false,
        error = null,
    )
}
