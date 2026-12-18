package app.smallthings.email.legacy.job

import android.content.ContentResolver
import android.content.Context
import androidx.work.WorkManager
import androidx.work.CoroutineWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.work.WorkerParameters
import app.smallthings.email.backend.LaunchBackend
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.core.preference.BackgroundOps
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountIdFactory

private const val TAG = "MailSyncWorker"

// IMPORTANT: Update LegacyMailWorkerFactory when moving this class and the FQCN no longer starts with "app.smallthings.email.legacy".
class MailSyncWorker(
    private val messagingController: MessagingController,
    private val accountManager: LegacyAccountManager,
    private val generalSettingsManager: GeneralSettingsManager,
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) { sync() }

    private suspend fun sync(): Result {
        val accountId = inputData.getString(EXTRA_ACCOUNT_UUID)?.let { AccountIdFactory.of(it) }
        requireNotNull(accountId)

        Log.d(TAG, "Executing periodic mail sync for account %s", accountId)

        val account = accountManager.findById(accountId)
        var stage = 0
        while (stage in 0..5) {
            val accepted = when (stage) {
                0 -> account != null
                1 -> !isBackgroundSyncDisabled()
                2 -> checkNotNull(account).isFinishedSetup
                3 -> checkNotNull(account).automaticCheckIntervalMinutes > 0
                4 -> !checkNotNull(account).incomingServerSettings.isMissingCredentials
                else -> checkNotNull(account).run {
                    incomingServerSettings.authenticationType != AuthType.XOAUTH2 || oAuthState != null
                }
            }
            stage = LaunchBackend.periodicAdvance(stage, accepted)
        }
        if (stage == 6) {
            return if (messagingController.performPeriodicMailSync(accountId)) Result.success() else Result.retry()
        }
        Log.d(TAG, LaunchBackend.periodicSkipMessage(stage))
        // Never cancel a replacement WorkSpec under the same unique name.
        if (stage == -1) WorkManager.getInstance(applicationContext).cancelWorkById(id)
        return Result.success()
    }

    private fun isBackgroundSyncDisabled(): Boolean {
        return when (generalSettingsManager.getConfig().network.backgroundOps) {
            BackgroundOps.NEVER -> true
            BackgroundOps.ALWAYS -> false
            BackgroundOps.WHEN_CHECKED_AUTO_SYNC -> !ContentResolver.getMasterSyncAutomatically()
        }
    }

    companion object {
        const val EXTRA_ACCOUNT_UUID = "accountUuid"
    }
}
