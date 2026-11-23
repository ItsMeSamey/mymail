package app.smallthings.email.compat.feature.account.oauth.domain.entity

import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState

sealed interface AuthorizationResult {

    data class Success(
        val state: AuthorizationState,
    ) : AuthorizationResult

    data class Failure(
        val error: Exception,
    ) : AuthorizationResult

    object BrowserNotAvailable : AuthorizationResult

    object Canceled : AuthorizationResult
}
