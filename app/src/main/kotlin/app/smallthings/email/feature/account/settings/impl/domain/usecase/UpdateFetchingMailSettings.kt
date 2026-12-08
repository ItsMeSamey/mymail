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
import app.smallthings.email.core.android.account.AccountMailSyncScheduler
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountRepository
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase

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
        frequencyMinutes: Int,
    ): Outcome<Unit, AccountSettingsDomainContract.AccountSettingError> = pollFrequencyLock.withLock {
        // Leaving the screen must not interrupt reconciliation after the interval is saved.
        withContext(NonCancellable) { updatePollFrequency(accountId, frequencyMinutes) }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun updatePollFrequency(
        accountId: AccountId,
        frequencyMinutes: Int,
    ): Outcome<Unit, AccountSettingsDomainContract.AccountSettingError> {
        val savedAccount = try {
            repository.update(accountId) { account -> account.copy(automaticCheckIntervalMinutes = frequencyMinutes) }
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
}
