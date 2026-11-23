package app.smallthings.email.compat.feature.account.edit

import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.legacy.mail.ServerSettings
import app.smallthings.email.feature.account.AccountId

interface AccountEditExternalContract {

    sealed interface AccountUpdaterResult {
        data class Success(val accountId: AccountId) : AccountUpdaterResult
        data class Failure(val error: AccountUpdaterFailure) : AccountUpdaterResult
    }

    sealed interface AccountUpdaterFailure {
        data class AccountNotFound(val accountId: AccountId) : AccountUpdaterFailure
        data class UnknownError(val error: Exception) : AccountUpdaterFailure
    }

    fun interface AccountServerSettingsUpdater {
        suspend fun updateServerSettings(
            accountId: AccountId,
            isIncoming: Boolean,
            serverSettings: ServerSettings,
            authorizationState: AuthorizationState?,
        ): AccountUpdaterResult
    }
}
