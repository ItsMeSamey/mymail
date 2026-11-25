package app.smallthings.email.compat.feature.account.common.data

import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountDisplayOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountSyncOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderSettings
import app.smallthings.email.legacy.mail.ServerSettings
import java.io.IOException

@Suppress("TooManyFunctions")
class InMemoryAccountStateRepository(
    private var state: AccountState = AccountState(),
) : AccountDomainContract.AccountStateRepository {
    private var serverGeneration = 0L

    @Synchronized
    override fun getState(): AccountState {
        return state
    }

    @Synchronized
    override fun setState(accountState: AccountState) {
        serverGeneration++
        state = accountState
    }

    @Synchronized
    override fun setEmailAddress(emailAddress: String) {
        if (state.emailAddress != emailAddress) serverGeneration++
        state = state.copy(emailAddress = emailAddress)
    }

    @Synchronized
    override fun setIncomingServerSettings(serverSettings: ServerSettings) {
        if (state.incomingServerSettings != serverSettings) serverGeneration++
        state = state.copy(incomingServerSettings = serverSettings)
    }

    @Synchronized
    override fun setOutgoingServerSettings(serverSettings: ServerSettings) {
        if (state.outgoingServerSettings != serverSettings) serverGeneration++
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
        serverGeneration++
        state = AccountState()
    }

    @Synchronized
    override fun bindServerOperation(expected: AccountState): AccountDomainContract.ServerOperation? {
        if (state != expected) return null
        val generation = serverGeneration
        val incoming = state.incomingServerSettings?.let { it.copy(extra = it.extra.toMap()) }
        val outgoing = state.outgoingServerSettings?.let { it.copy(extra = it.extra.toMap()) }
        return object : AccountDomainContract.ServerOperation {
            private var authorization = state.authorizationState?.value

            private fun isSameStageLocked(): Boolean =
                serverGeneration == generation &&
                    state.incomingServerSettings == incoming &&
                    state.outgoingServerSettings == outgoing

            private fun isCurrentLocked(): Boolean =
                isSameStageLocked() && state.authorizationState?.value == authorization

            override fun isCurrent(): Boolean = synchronized(this@InMemoryAccountStateRepository) { isCurrentLocked() }

            override fun getAuthorizationState(): String? = synchronized(this@InMemoryAccountStateRepository) {
                if (!isCurrentLocked()) throw superseded()
                authorization
            }

            override fun updateAuthorizationState(authorizationState: String?) {
                if (!commitAuthorizationState(AuthorizationState(authorizationState))) throw superseded()
            }

            override fun updateAuthorizationStateIfUnchanged(expected: String?, authorizationState: String?): Boolean =
                synchronized(this@InMemoryAccountStateRepository) {
                    authorization == expected && commitAuthorizationState(AuthorizationState(authorizationState))
                }

            override fun commitAuthorizationState(authorizationState: AuthorizationState): Boolean =
                synchronized(this@InMemoryAccountStateRepository) {
                    if (!isCurrentLocked()) return@synchronized false
                    authorization = authorizationState.value
                    state = state.copy(authorizationState = authorizationState)
                    true
                }

            override fun revokeAuthorizationForStage(): Boolean = synchronized(this@InMemoryAccountStateRepository) {
                if (!isSameStageLocked()) return@synchronized false
                // A refresh may have rotated this stage's grant. Retire every operation that could restore it.
                serverGeneration++
                state = state.copy(authorizationState = null)
                true
            }

            override fun commitSpecialFolderSettings(settings: SpecialFolderSettings): Boolean =
                synchronized(this@InMemoryAccountStateRepository) {
                    if (!isCurrentLocked()) return@synchronized false
                    state = state.copy(specialFolderSettings = settings)
                    true
                }
        }
    }

    private fun superseded() = IOException("Account setup changed; retry the server operation")
}
