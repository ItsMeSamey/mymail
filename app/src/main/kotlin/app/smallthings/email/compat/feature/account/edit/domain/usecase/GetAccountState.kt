package app.smallthings.email.compat.feature.account.edit.domain.usecase

import app.smallthings.email.compat.feature.account.common.domain.AccountDomainContract
import app.smallthings.email.compat.feature.account.common.domain.entity.AccountState
import app.smallthings.email.compat.feature.account.common.domain.entity.AuthorizationState
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract.AccountServerSettingsUpdater
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract.AccountUpdaterFailure
import app.smallthings.email.compat.feature.account.edit.AccountEditExternalContract.AccountUpdaterResult
import app.smallthings.email.compat.feature.account.edit.domain.AccountEditDomainContract.UseCase
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.mail.ServerSettings

class GetAccountState(
    private val accountStateRepository: AccountDomainContract.AccountStateRepository,
) : UseCase.GetAccountState {
    override suspend fun execute(accountId: AccountId): AccountState {
        val accountState = accountStateRepository.getState()
        return if (accountState.id == accountId) {
            accountState
        } else {
            error("Account state for $accountId not found")
        }
    }
}

class SaveServerSettings(
    private val getAccountState: UseCase.GetAccountState,
    private val serverSettingsUpdater: AccountServerSettingsUpdater,
) : UseCase.SaveServerSettings {
    override suspend fun execute(accountId: AccountId, isIncoming: Boolean) {
        val accountState = getAccountState.execute(accountId)

        val serverSettings = accountState.getServerSettings(isIncoming)
        val authorizationState = accountState.authorizationState

        if (serverSettings != null) {
            updateServerSettings(accountId, isIncoming, serverSettings, authorizationState)
        } else {
            error("Server settings not found")
        }
    }

    private suspend fun updateServerSettings(
        accountId: AccountId,
        isIncoming: Boolean,
        serverSettings: ServerSettings,
        authorizationState: AuthorizationState?,
    ) {
        val result = serverSettingsUpdater.updateServerSettings(
            accountId = accountId,
            isIncoming = isIncoming,
            serverSettings = serverSettings,
            authorizationState = authorizationState,
        )

        if (result is AccountUpdaterResult.Failure) {
            if (result.error == AccountUpdaterFailure.MailboxChangeRequiresNewAccount) {
                throw MailboxChangeRequiresNewAccountException()
            }
            error("Server settings update failed")
        }
    }

    private fun AccountState.getServerSettings(isIncoming: Boolean): ServerSettings? {
        return if (isIncoming) incomingServerSettings else outgoingServerSettings
    }
}

internal class MailboxChangeRequiresNewAccountException : IllegalStateException()
