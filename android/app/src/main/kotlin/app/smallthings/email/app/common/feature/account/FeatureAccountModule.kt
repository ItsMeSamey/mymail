package app.smallthings.email.app.common.feature.account

import android.content.Context
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import app.smallthings.email.android.R
import app.smallthings.email.app.common.account.data.DefaultLegacyAccountManager
import app.smallthings.email.app.common.feature.account.usecase.DefaultDeleteAccount
import app.smallthings.email.app.common.feature.account.usecase.DefaultGetDefaultAccountId
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.account.AccountRepository
import app.smallthings.email.feature.account.settings.api.BackgroundAccountRemover
import app.smallthings.email.feature.account.usecase.DeleteAccount
import app.smallthings.email.feature.account.usecase.GetDefaultAccountId
import app.smallthings.email.legacy.notification.BackgroundWorkNotificationController
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

internal val appCommonFeatureAccountModule = module {
    factory<GetDefaultAccountId> {
        DefaultGetDefaultAccountId(
            accountManager = get(),
        )
    }

    factory<DeleteAccount> {
        DefaultDeleteAccount(
            accountRepository = get(),
        )
    }

    single<AccountRepository> {
        DefaultAccountRepository(
            accountManager = get<DefaultLegacyAccountManager>(),
        )
    }

    factory {
        AccountRemover(
            localStoreProvider = get(),
            messagingController = get(),
            backendManager = get(),
            localKeyStoreManager = get(),
            accountManager = get(),
            accountRepository = get(),
            avatarImageRepository = get(),
            messageStoreManager = get(),
            mailSyncWorkerManager = get(),
            backgroundAccountRemover = get(),
            logger = get(),
            removalGate = getOrNull(),
        )
    }
    factory { (parameters: WorkerParameters) ->
        AccountRemoverWorker(
            accountRemover = get(),
            notificationController = get(),
            context = androidContext(),
            workerParams = parameters,
        )
    }
    factory<BackgroundAccountRemover> {
        DefaultBackgroundAccountRemover(
            context = androidContext(),
            accountManager = get(),
        )
    }
}

fun interface AccountRemovalGate {
    fun remove(accountId: String, removeAccount: () -> Unit)
}

/**
 * A [androidx.work.Worker] to remove an account in the background.
 */
// IMPORTANT: Update LegacyMailWorkerFactory when moving this class and the FQCN no longer starts with "app.smallthings.email.legacy".
class AccountRemoverWorker(
    private val accountRemover: AccountRemover,
    private val notificationController: BackgroundWorkNotificationController,
    context: Context,
    workerParams: WorkerParameters,
) : Worker(context, workerParams) {

    override fun doWork(): Result {
        val accountId = requireNotNull(
            inputData.getString(ARG_ACCOUNT_UUID)?.let { AccountIdFactory.of(it) },
        ) { "No account UUID provided" }

        return try {
            accountRemover.removeAccountIfOwned(accountId, inputData.getString(ARG_REMOVAL_ID))
            Result.success()
        } catch (_: MailSyncCleanupException) {
            Result.retry()
        }
    }

    override fun getForegroundInfo(): ForegroundInfo {
        val notificationText = applicationContext.getString(R.string.background_work_notification_remove_account)
        val notificationId = notificationController.notificationId
        val notification = notificationController.createNotification(notificationText)
        return ForegroundInfo(notificationId, notification)
    }

    companion object {
        private const val ARG_ACCOUNT_UUID = "accountUuid"
        private const val ARG_REMOVAL_ID = "removalId"

        fun enqueueRemoveAccountWorker(context: Context, accountId: AccountId, removalId: String?) {
            val data = Data.Builder()
                .putString(ARG_ACCOUNT_UUID, accountId.toString())
                .putString(ARG_REMOVAL_ID, removalId)
                .build()

            val request = OneTimeWorkRequest.Builder(AccountRemoverWorker::class.java)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setInputData(data)
                .build()

            WorkManager.getInstance(context).enqueue(request)
        }
    }
}

internal class DefaultAccountRepository(
    private val accountManager: DefaultLegacyAccountManager,
) : AccountRepository {
    @Synchronized
    override fun delete(accountId: AccountId) {
        accountManager.delete(accountId)
    }
}
