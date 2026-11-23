package app.smallthings.email.feature.account.settings.impl.domain.usecase

import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.android.account.Expunge
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountRepository
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UpdateFetchingMailSettingsCommand as Command

internal class UpdateFetchingMailSettings(
    private val repository: LegacyAccountRepository,
) : UseCase.UpdateFetchingMailSettings {

    override suspend fun invoke(
        accountId: AccountId,
        command: Command,
    ): Outcome<Unit, AccountSettingsDomainContract.AccountSettingError> {
        repository.update(accountId) { account -> account.updatedWith(command) }
            ?: return Outcome.failure(
                AccountSettingsDomainContract.AccountSettingError.NotFound(
                    "Account not found",
                ),
            )

        return Outcome.success(Unit)
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private fun LegacyAccount.updatedWith(command: Command): LegacyAccount {
        val account = this
        return when (command) {
            is Command.UpdateLocalFolderSize -> {
                account.copy(displayCount = command.value)
            }

            is Command.UpdateSyncMessageFrom -> {
                account.copy(maximumPolledMessageAge = command.value)
            }

            is Command.UpdateFetchMessageUpTo -> {
                account.copy(maximumAutoDownloadMessageSize = command.value)
            }

            is Command.UpdateFolderPollFrequency -> {
                account.copy(automaticCheckIntervalMinutes = command.value)
            }

            is Command.UpdateSyncServerDeletions -> {
                account.copy(isSyncRemoteDeletions = command.value)
            }

            is Command.UpdateMarkAsReadWhenDeleted -> {
                account.copy(isMarkMessageAsReadOnDelete = command.value)
            }

            is Command.UpdateDeletePolicy -> {
                account.copy(
                    deletePolicy = when (command.value) {
                        "NEVER" -> DeletePolicy.NEVER
                        "ON_DELETE" -> DeletePolicy.ON_DELETE
                        "MARK_AS_READ" -> DeletePolicy.MARK_AS_READ
                        else -> error("Invalid delete policy value: ${command.value}")
                    },
                )
            }

            is Command.UpdateExpungePolicy -> {
                account.copy(
                    expungePolicy = when (command.value) {
                        "EXPUNGE_IMMEDIATELY" -> Expunge.EXPUNGE_IMMEDIATELY
                        "EXPUNGE_ON_POLL" -> Expunge.EXPUNGE_ON_POLL
                        "EXPUNGE_MANUALLY" -> Expunge.EXPUNGE_MANUALLY
                        else -> error("Invalid expunge policy value: ${command.value}")
                    },
                )
            }

            is Command.UpdateMaxPushFolders -> {
                account.copy(maxPushFolders = command.value)
            }

            is Command.UpdateIdleRefreshMinutes -> {
                account.copy(idleRefreshMinutes = command.value)
            }
        }
    }
}
