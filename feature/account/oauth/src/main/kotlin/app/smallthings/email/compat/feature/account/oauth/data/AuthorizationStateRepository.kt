package app.smallthings.email.compat.feature.account.oauth.data

import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.oauth.domain.AccountOAuthDomainContract

class AuthorizationStateRepository : AccountOAuthDomainContract.AuthorizationStateRepository {
    override fun isAuthorized(authorizationState: AuthorizationState): Boolean {
        val authState = authorizationState.toAuthState()

        return authState.isAuthorized
    }
}
