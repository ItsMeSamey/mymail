package app.smallthings.email.compat.feature.account.common.data

import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountDisplayOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountSyncOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderSettings
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage

@Suppress("TooManyFunctions")
class InMemoryAccountStateRepository(
    private var state: AccountState = AccountState(),
) : AccountDomainContract.AccountStateRepository, AuthStateStorage {

    @Synchronized
    override fun getState(): AccountState {
        return state
    }

    @Synchronized
    override fun setState(accountState: AccountState) {
        state = accountState
    }

    @Synchronized
    override fun setEmailAddress(emailAddress: String) {
        state = state.copy(emailAddress = emailAddress)
    }

    @Synchronized
    override fun setIncomingServerSettings(serverSettings: ServerSettings) {
        state = state.copy(incomingServerSettings = serverSettings)
    }

    @Synchronized
    override fun setOutgoingServerSettings(serverSettings: ServerSettings) {
        state = state.copy(outgoingServerSettings = serverSettings)
    }

    @Synchronized
    override fun setAuthorizationState(authorizationState: AuthorizationState) {
        state = state.copy(authorizationState = authorizationState)
    }

    @Synchronized
    override fun setSpecialFolderSettings(specialFolderSettings: SpecialFolderSettings) {
        state = state.copy(specialFolderSettings = specialFolderSettings)
    }

    @Synchronized
    override fun setDisplayOptions(displayOptions: AccountDisplayOptions) {
        state = state.copy(displayOptions = displayOptions)
    }

    @Synchronized
    override fun setSyncOptions(syncOptions: AccountSyncOptions) {
        state = state.copy(syncOptions = syncOptions)
    }

    @Synchronized
    override fun clear() {
        state = AccountState()
    }

    @Synchronized
    override fun getAuthorizationState(): String? {
        return state.authorizationState?.value
    }

    @Synchronized
    override fun updateAuthorizationState(authorizationState: String?) {
        state = state.copy(authorizationState = AuthorizationState(authorizationState))
    }
}
