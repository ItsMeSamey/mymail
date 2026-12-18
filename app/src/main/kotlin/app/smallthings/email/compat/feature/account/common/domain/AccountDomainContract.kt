package app.smallthings.email.compat.feature.account.common.domain

import app.smallthings.email.compat.feature.account.common.domain.entity.AccountDisplayOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountSyncOptions
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.common.domain.entity.SpecialFolderSettings
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.legacy.mail.oauth.AuthStateStorage

interface AccountDomainContract {

    interface ServerOperation : AuthStateStorage {
        fun isCurrent(): Boolean
        fun commitAuthorizationState(authorizationState: AuthorizationState): Boolean
        fun revokeAuthorizationForStage(): Boolean
        fun commitSpecialFolderSettings(settings: SpecialFolderSettings): Boolean
    }

    @Suppress("TooManyFunctions")
    interface AccountStateRepository {
        fun getState(): AccountState

        fun setState(accountState: AccountState)

        fun setEmailAddress(emailAddress: String)

        fun setIncomingServerSettings(serverSettings: ServerSettings)

        fun setOutgoingServerSettings(serverSettings: ServerSettings)

        fun setAuthorizationState(authorizationState: AuthorizationState)

        fun setSpecialFolderSettings(specialFolderSettings: SpecialFolderSettings)

        fun setDisplayOptions(displayOptions: AccountDisplayOptions)

        fun setSyncOptions(syncOptions: AccountSyncOptions)

        fun bindServerOperation(expected: AccountState): ServerOperation? = null

        fun clear()
    }
}
