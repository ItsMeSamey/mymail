package app.smallthings.email.compat.feature.account.common.domain.entity

import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.feature.account.AccountId

data class AccountState(
    val id: AccountId? = null,
    val emailAddress: String? = null,
    val incomingServerSettings: ServerSettings? = null,
    val outgoingServerSettings: ServerSettings? = null,
    val authorizationState: AuthorizationState? = null,
    val specialFolderSettings: SpecialFolderSettings? = null,
    val displayOptions: AccountDisplayOptions? = null,
    val syncOptions: AccountSyncOptions? = null,
    // Persisted privacy returned by the loader; validation refreshes it for every transport probe.
    val isHideUserAgent: Boolean = false,
)
