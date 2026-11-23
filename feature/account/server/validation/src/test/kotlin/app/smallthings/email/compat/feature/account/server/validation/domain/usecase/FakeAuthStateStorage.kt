package app.smallthings.email.compat.feature.account.server.validation.domain.usecase

import app.smallthings.email.legacy.mail.oauth.AuthStateStorage

class FakeAuthStateStorage(
    private var authorizationState: String? = null,
) : AuthStateStorage {
    override fun getAuthorizationState(): String? = authorizationState

    override fun updateAuthorizationState(authorizationState: String?) {
        this.authorizationState = authorizationState
    }
}
