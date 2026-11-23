package app.smallthings.email.compat.feature.account.oauth.domain.entity

import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState

sealed interface OAuthResult {
    data class Success(
        val authorizationState: AuthorizationState,
    ) : OAuthResult

    object Failure : OAuthResult
}
