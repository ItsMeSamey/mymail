package app.smallthings.email.compat.feature.account.common.domain.entity

import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.feature.account.AccountId

data class Account(
    val id: AccountId,
    val emailAddress: String,
    val incomingServerSettings: ServerSettings,
    val outgoingServerSettings: ServerSettings,
    val authorizationState: String?,
    val specialFolderSettings: SpecialFolderSettings?,
    val options: AccountOptions,
)
