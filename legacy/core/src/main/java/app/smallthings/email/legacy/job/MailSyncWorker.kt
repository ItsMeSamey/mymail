package app.smallthings.email.legacy.job

import android.content.ContentResolver
import android.content.Context
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mail.AuthType
import app.smallthings.email.core.android.account.LegacyAccount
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
) : Worker(context, parameters) {

    override fun doWork(): Result {
        val accountId = inputData.getString(EXTRA_ACCOUNT_UUID)?.let { AccountIdFactory.of(it) }
        requireNotNull(accountId)

        Log.d(TAG, "Executing periodic mail sync for account %s", accountId)

        val account = accountManager.findById(accountId)
        if (account == null) {
            Log.d(TAG, "Retiring periodic mail sync for a missing account.")
            // Periodic work repeats even after Result.failure(). Cancel only this WorkSpec:
            // a replacement under the same unique name may already belong to a restored account.
            WorkManager.getInstance(applicationContext).cancelWorkById(id)
            return Result.success()
        }

        if (isBackgroundSyncDisabled()) {
            Log.d(TAG, "Background sync is disabled. Skipping mail sync.")
            return Result.success()
        }

        if (!account.isFinishedSetup) {
            Log.d(TAG, "Account is not active. Skipping periodic mail sync.")
            return Result.success()
        }

        if (account.isPeriodicMailSyncDisabled) {
            Log.d(TAG, "Periodic mail sync has been disabled for this account. Skipping mail sync.")
            return Result.success()
        }

        if (account.incomingServerSettings.isMissingCredentials) {
            Log.d(TAG, "Password for this account is missing. Skipping mail sync.")
            return Result.success()
        }

        if (account.incomingServerSettings.authenticationType == AuthType.XOAUTH2 && account.oAuthState == null) {
            Log.d(TAG, "Account requires sign-in. Skipping mail sync.")
            return Result.success()
        }

        val success = messagingController.performPeriodicMailSync(accountId)

        return if (success) Result.success() else Result.retry()
    }

    private fun isBackgroundSyncDisabled(): Boolean {
        return when (generalSettingsManager.getConfig().network.backgroundOps) {
            BackgroundOps.NEVER -> true
            BackgroundOps.ALWAYS -> false
            BackgroundOps.WHEN_CHECKED_AUTO_SYNC -> !ContentResolver.getMasterSyncAutomatically()
        }
    }

    private val LegacyAccount.isPeriodicMailSyncDisabled
        get() = automaticCheckIntervalMinutes <= 0

    companion object {
        const val EXTRA_ACCOUNT_UUID = "accountUuid"
    }
}
