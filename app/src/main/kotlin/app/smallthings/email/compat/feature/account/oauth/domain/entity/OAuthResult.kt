package app.smallthings.email.compat.feature.account.oauth.domain.entity

import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState

sealed interface OAuthResult {
    val attemptId: String
    data class Success(
        val authorizationState: AuthorizationState,
        override val attemptId: String,
    ) : OAuthResult

    data class Failure(override val attemptId: String) : OAuthResult
}
