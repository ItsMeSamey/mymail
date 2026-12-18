package app.smallthings.email.legacy.job

import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.Operation
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.await
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.backend.LaunchBackend
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.core.preference.BackgroundOps
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountId

private const val TAG = "MailSyncWorkerManager"

class MailSyncWorkerManager
@OptIn(ExperimentalTime::class)
constructor(
    private val workManager: WorkManager,
    private val accountManager: LegacyAccountManager,
    val clock: Clock,
    val syncDebugLogger: Logger,
    val generalSettingsManager: GeneralSettingsManager,
) {

    fun scheduleMailSync(account: LegacyAccount) {
        submitMailSync(account.id)
    }

    suspend fun reconcileMailSync(account: LegacyAccount) {
        submitMailSync(account.id).await()
    }

    // Read eligibility and submit work under the same monitor as removal. WorkManager serializes
    // the submitted operations. Waiting for their results must stay outside this monitor.
    @Synchronized
    private fun submitMailSync(accountId: AccountId): Operation {
        val account = accountManager.findById(accountId)
        return if (account != null && account.isFinishedSetup) {
            enqueueMailSyncWork(account) ?: cancelMailSyncWork(accountId)
        } else {
            cancelMailSyncWork(accountId)
        }
    }

    @Synchronized
    fun cancelMailSyncIfMissing(accountId: AccountId): Operation? {
        if (accountManager.findById(accountId) != null) return null
        return cancelMailSyncWork(accountId)
    }

    private fun cancelMailSyncWork(accountId: AccountId): Operation {
        Log.v(TAG, "Canceling mail sync worker for %s", accountId)
        return workManager.cancelUniqueWork(createUniqueWorkName(accountId))
    }

    @OptIn(ExperimentalTime::class)
    private fun enqueueMailSyncWork(account: LegacyAccount): Operation? {
        if (generalSettingsManager.getConfig().network.backgroundOps == BackgroundOps.NEVER) return null
        val minutes = account.automaticCheckIntervalMinutes
        val delay = LaunchBackend.periodicDelayV1(minutes, account.lastSyncTime, clock.now().toEpochMilliseconds())
        if (delay < 0) return null
        syncDebugLogger.info(TAG, null) { "Scheduling mail sync every $minutes minutes after $delay ms" }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresStorageNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<MailSyncWorker>(minutes.toLong(), TimeUnit.MINUTES)
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_DELAY_MINUTES, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .setInputData(workDataOf(MailSyncWorker.EXTRA_ACCOUNT_UUID to account.id.toString()))
            .addTag(MAIL_SYNC_TAG)
            .build()

        return workManager.enqueueUniquePeriodicWork(
            createUniqueWorkName(account.id), ExistingPeriodicWorkPolicy.REPLACE, request,
        )
    }

    private fun createUniqueWorkName(accountId: AccountId): String {
        return "$MAIL_SYNC_TAG:$accountId"
    }

    companion object {
        const val INTERVAL_MINUTES_NEVER = -1
        const val MAIL_SYNC_TAG = "MailSync"
        private const val INITIAL_BACKOFF_DELAY_MINUTES = 5L
    }
}
