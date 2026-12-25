package app.smallthings.email.feature.account.settings.impl.domain.usecase

import app.smallthings.email.backend.LaunchBackend
import app.smallthings.email.core.android.account.AccountMailSyncScheduler
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountRepository
import app.smallthings.email.core.android.account.ShowPictures
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UpdateReadMessageSettingsCommand
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UpdateSearchSettingsCommand
import app.smallthings.email.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase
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

internal class GetLegacyAccount(
    private val repository: LegacyAccountRepository,
) : UseCase.GetLegacyAccount {
    override suspend fun invoke(
        accountId: AccountId,
    ): Outcome<LegacyAccount, AccountSettingsDomainContract.AccountSettingError> {
        val account = repository.observeById(accountId).firstOrNull()
        if (account != null) {
            return Outcome.success(account)
        }
        return Outcome.failure(AccountSettingsDomainContract.AccountSettingError.NotFound("Account not found"))
    }
}

internal class UpdateFetchingMailSettings(
    private val repository: LegacyAccountRepository,
    private val mailSyncScheduler: AccountMailSyncScheduler,
) : UseCase.UpdateFetchingMailSettings, UseCase.PollingReconciliation {
    private val pollFrequencyLock = Mutex()
    private val pendingPollFrequencies = MutableStateFlow<Map<AccountId, Int>>(emptyMap())

    override fun observePendingFrequency(accountId: AccountId): Flow<Int?> =
        pendingPollFrequencies.map { it[accountId] }.distinctUntilChanged()

    override suspend fun retry(accountId: AccountId) = change(accountId, null)

    override suspend fun invoke(
        accountId: AccountId,
        frequencyMinutes: Int,
    ): Outcome<Unit, AccountSettingsDomainContract.AccountSettingError> =
        change(accountId, frequencyMinutes).fold(
            onSuccess = { Outcome.success(Unit) },
            onFailure = { Outcome.failure(it) },
        )

    private suspend fun change(
        accountId: AccountId,
        minutes: Int?,
    ): Outcome<Int?, AccountSettingsDomainContract.AccountSettingError> = pollFrequencyLock.withLock {
        // Admission, persistence and scheduling share the existing app-wide owner.
        withContext(NonCancellable) {
            val plan = PollingPlan(LaunchBackend.pollingV1(minutes == null, accountId in pendingPollFrequencies.value))
            execute(accountId, minutes, plan)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun execute(
        accountId: AccountId,
        minutes: Int?,
        plan: PollingPlan,
    ): Outcome<Int?, AccountSettingsDomainContract.AccountSettingError> {
        val command = plan.command
        val savedAccount = try {
            when (command) {
                Command.Idle -> return Outcome.success(null)
                Command.ReadLatest -> repository.observeById(accountId).firstOrNull()
                Command.Persist -> repository.update(accountId) {
                    it.copy(automaticCheckIntervalMinutes = checkNotNull(minutes))
                }
            }
        } catch (e: CancellationException) {
            publish(plan.storeCancelled, accountId)
            throw e
        } catch (_: Exception) {
            publish(plan.storeFailed, accountId)
            val message = if (command == Command.ReadLatest) {
                "Unable to read saved mail polling frequency"
            } else {
                "Unable to save mail polling frequency"
            }
            return Outcome.failure(AccountSettingsDomainContract.AccountSettingError.StorageError(message))
        }
        if (savedAccount == null) {
            publish(plan.missing, accountId)
            return Outcome.failure(AccountSettingsDomainContract.AccountSettingError.NotFound("Account not found"))
        }

        return try {
            mailSyncScheduler.reconcile(savedAccount)
            publish(plan.reconciled, savedAccount.id, savedAccount)
            Outcome.success(savedAccount.automaticCheckIntervalMinutes)
        } catch (e: CancellationException) {
            publish(plan.scheduleCancelled, savedAccount.id, savedAccount)
            throw e
        } catch (_: Exception) {
            publish(plan.scheduleFailed, savedAccount.id, savedAccount)
            Outcome.failure(
                AccountSettingsDomainContract.AccountSettingError.StorageError(
                    "Mail polling frequency was saved, but scheduling could not be updated",
                ),
            )
        }
    }

    private fun publish(effect: Pending, id: AccountId, saved: LegacyAccount? = null) {
        when (effect) {
            Pending.Keep -> Unit
            Pending.Clear -> pendingPollFrequencies.value -= id
            Pending.RememberSaved -> pendingPollFrequencies.value += id to checkNotNull(saved).automaticCheckIntervalMinutes
        }
    }
}

// Wire order in account_state::polling::plan_v1. No account or interval crosses JNI.
private enum class Command { Idle, Persist, ReadLatest }
private enum class Pending { Keep, Clear, RememberSaved }

@JvmInline
private value class PollingPlan(private val bits: Int) {
    val command get() = Command.entries[bits and 3]
    val missing get() = at(2)
    val storeFailed get() = at(4)
    val storeCancelled get() = at(6)
    val reconciled get() = at(8)
    val scheduleFailed get() = at(10)
    val scheduleCancelled get() = at(12)
    private fun at(shift: Int) = Pending.entries[(bits ushr shift) and 3]
}

internal class UpdateReadEmailSettings(
    private val repository: LegacyAccountRepository,
) : UseCase.UpdateReadMailSettings {
    override suspend fun invoke(
        accountId: AccountId,
        command: UpdateReadMessageSettingsCommand,
    ): Outcome<Unit, AccountSettingsDomainContract.AccountSettingError> {
        return repository.update(accountId) { account -> account.updatedWith(command) }
            ?.let { Outcome.success(Unit) }
            ?: Outcome.failure(AccountSettingsDomainContract.AccountSettingError.NotFound("Account not found"))
    }

    private fun LegacyAccount.updatedWith(command: UpdateReadMessageSettingsCommand): LegacyAccount {
        return when (command) {
            is UpdateReadMessageSettingsCommand.UpdateShowPictures -> {
                when (command.value) {
                    ShowPictures.NEVER.name -> copy(showPictures = ShowPictures.NEVER)
                    ShowPictures.ALWAYS.name -> copy(showPictures = ShowPictures.ALWAYS)
                    ShowPictures.ONLY_FROM_CONTACTS.name -> copy(showPictures = ShowPictures.ONLY_FROM_CONTACTS)
                    else -> this
                }
            }
        }
    }
}

internal class UpdateSearchSettings(
    private val repository: LegacyAccountRepository,
) : UseCase.UpdateSearchSettings {
    override suspend fun invoke(
        accountId: AccountId,
        command: UpdateSearchSettingsCommand,
    ): Outcome<Unit, AccountSettingsDomainContract.AccountSettingError> {
        return repository.update(accountId) { account: LegacyAccount ->
            when (command) {
                is UpdateSearchSettingsCommand.UpdateServerSearchLimit -> {
                    account.copy(remoteSearchNumResults = command.value)
                }
            }
        }
            ?.let { Outcome.success(Unit) }
            ?: Outcome.failure(AccountSettingsDomainContract.AccountSettingError.NotFound("Account not found"))
    }
}
