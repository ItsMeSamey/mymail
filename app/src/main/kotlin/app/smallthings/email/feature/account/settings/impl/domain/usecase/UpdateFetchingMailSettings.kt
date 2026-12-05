package app.smallthings.email.feature.account.settings.impl.domain.usecase

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.components.core.outcome.fold
import app.smallthings.email.core.android.account.DeletePolicy
import app.smallthings.email.core.android.account.Expunge
import app.smallthings.email.core.android.account.AccountMailSyncScheduler
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountRepository
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UpdateFetchingMailSettingsCommand as Command

internal class UpdateFetchingMailSettings(
    private val repository: LegacyAccountRepository,
    private val mailSyncScheduler: AccountMailSyncScheduler,
) : UseCase.UpdateFetchingMailSettings, UseCase.PollingReconciliation {
    private val pollFrequencyLock = Mutex()
    private val pendingPollFrequencies = MutableStateFlow<Map<AccountId, Int>>(emptyMap())

    override fun observePendingFrequency(accountId: AccountId): Flow<Int?> =
        pendingPollFrequencies.map { it[accountId] }.distinctUntilChanged()

    override suspend fun retry(accountId: AccountId): Outcome<Int?, AccountSettingsDomainContract.AccountSettingError> =
        pollFrequencyLock.withLock {
            withContext(NonCancellable) {
                if (accountId !in pendingPollFrequencies.value) {
                    Outcome.success(null)
                } else {
                    retryPendingFrequency(accountId)
                }
            }
        }

    override suspend fun invoke(
        accountId: AccountId,
        command: Command,
    ): Outcome<Unit, AccountSettingsDomainContract.AccountSettingError> {
        if (command is Command.UpdateFolderPollFrequency) {
            return pollFrequencyLock.withLock {
                // A user leaving the screen must not interrupt reconciliation after the setting is committed.
                withContext(NonCancellable) { updatePollFrequency(accountId, command) }
            }
        }

        repository.update(accountId) { account -> account.updatedWith(command) }
            ?: return Outcome.failure(
                AccountSettingsDomainContract.AccountSettingError.NotFound(
                    "Account not found",
                ),
            )

        return Outcome.success(Unit)
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun updatePollFrequency(
        accountId: AccountId,
        command: Command.UpdateFolderPollFrequency,
    ): Outcome<Unit, AccountSettingsDomainContract.AccountSettingError> {
        val savedAccount = try {
            repository.update(accountId) { account -> account.updatedWith(command) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return Outcome.failure(
                AccountSettingsDomainContract.AccountSettingError.StorageError("Unable to save mail polling frequency"),
            )
        }
        if (savedAccount == null) {
            pendingPollFrequencies.value -= accountId
            return Outcome.failure(AccountSettingsDomainContract.AccountSettingError.NotFound("Account not found"))
        }
        return reconcile(savedAccount)
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun retryPendingFrequency(
        accountId: AccountId,
    ): Outcome<Int, AccountSettingsDomainContract.AccountSettingError> {
        val savedAccount = try {
            repository.observeById(accountId).firstOrNull()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return Outcome.failure(
                AccountSettingsDomainContract.AccountSettingError.StorageError("Unable to read saved mail polling frequency"),
            )
        }
        if (savedAccount == null) {
            pendingPollFrequencies.value -= accountId
            return Outcome.failure(AccountSettingsDomainContract.AccountSettingError.NotFound("Account not found"))
        }
        return reconcile(savedAccount).fold(
            onSuccess = { Outcome.success(savedAccount.automaticCheckIntervalMinutes) },
            onFailure = { Outcome.failure(it) },
        )
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun reconcile(
        savedAccount: LegacyAccount,
    ): Outcome<Unit, AccountSettingsDomainContract.AccountSettingError> {
        return try {
            mailSyncScheduler.reconcile(savedAccount)
            pendingPollFrequencies.value -= savedAccount.id
            Outcome.success(Unit)
        } catch (e: CancellationException) {
            // The setting is already committed even when the scheduler cancels.
            pendingPollFrequencies.value += savedAccount.id to savedAccount.automaticCheckIntervalMinutes
            throw e
        } catch (_: Exception) {
            pendingPollFrequencies.value += savedAccount.id to savedAccount.automaticCheckIntervalMinutes
            Outcome.failure(
                AccountSettingsDomainContract.AccountSettingError.StorageError(
                    "Mail polling frequency was saved, but scheduling could not be updated",
                ),
            )
        }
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
