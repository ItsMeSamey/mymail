package app.smallthings.email.legacy.job

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import app.smallthings.email.core.android.account.AccountMailSyncScheduler
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import java.util.concurrent.TimeUnit
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import net.thunderbird.components.core.logging.Logger
import org.koin.core.parameter.parametersOf
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.java.KoinJavaComponent.getKoin

val jobModule = module {
    single { WorkManagerConfigurationProvider(workerFactory = get()) }
    single<WorkerFactory> { LegacyMailWorkerFactory() }
    single { WorkManager.getInstance(get<Context>()) }
    single {
        LegacyMailJobManager(
            workManager = get(),
            accountManager = get(),
            mailSyncWorkerManager = get(),
            syncDebugFileLogManager = get(),
        )
    }
    single {
        @OptIn(ExperimentalTime::class)
        MailSyncWorkerManager(
            workManager = get(),
            accountManager = get(),
            clock = get(),
            syncDebugLogger = get<Logger>(named("syncDebug")),
            generalSettingsManager = get(),
        )
    }
    factory<AccountMailSyncScheduler> {
        val workerManager = get<MailSyncWorkerManager>()
        AccountMailSyncScheduler(workerManager::reconcileMailSync)
    }
    factory { (parameters: WorkerParameters) ->
        MailSyncWorker(
            messagingController = get(),
            accountManager = get(),
            context = get(),
            generalSettingsManager = get(),
            parameters = parameters,
        )
    }
    factory {
        FileLogLimitWorkManager(workManager = get())
    }
    factory { (parameters: WorkerParameters) ->
        SyncDebugWorker(
            context = get(),
            baseLogger = get<Logger>(),
            logExporter = get(),
            debugLogConfigurator = get(),
            generalSettingsManager = get(),
            parameters = parameters,
            isDebugBuild = get<PlatformConfigProvider>().isDebug,
        )
    }
}

class FileLogLimitWorkManager(
    private val workManager: WorkManager,
) {
    suspend fun scheduleFileLogTimeLimit(contentUriString: String): Flow<WorkInfo?> {
        val data = workDataOf("exportUriString" to contentUriString)
        val workRequest: OneTimeWorkRequest =
            OneTimeWorkRequestBuilder<SyncDebugWorker>()
                .setInitialDelay(TWENTY_FOUR_HOURS, TimeUnit.HOURS)
                .setInputData(data)
                .addTag(SYNC_TAG)
                .setBackoffCriteria(BackoffPolicy.LINEAR, INITIAL_BACKOFF_DELAY_MINUTES, TimeUnit.MINUTES)
                .build()
        try {
            workManager.enqueueUniqueWork(SYNC_TAG, ExistingWorkPolicy.REPLACE, workRequest).await()
        } catch (error: CancellationException) {
            workManager.cancelWorkById(workRequest.id)
            throw error
        }
        return workManager.getWorkInfoByIdFlow(workRequest.id)
    }

    fun cancelFileLogTimeLimit() {
        workManager.cancelUniqueWork(SYNC_TAG)
    }

    companion object {
        const val SYNC_TAG = "sync_debug_timer"
        private const val INITIAL_BACKOFF_DELAY_MINUTES = 5L
        private const val TWENTY_FOUR_HOURS = 24L
    }
}

class LegacyMailWorkerFactory : WorkerFactory() {
    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker? {
        // Don't attempt to load classes outside of our namespace.
        if (!workerClassName.startsWith("app.smallthings.email.legacy") &&
            !workerClassName.startsWith("app.smallthings.email.app.common")) {
            return null
        }

        val workerClass = Class.forName(workerClassName).kotlin
        return getKoin().getOrNull(workerClass) { parametersOf(workerParameters) }
    }
}

class WorkManagerConfigurationProvider(private val workerFactory: WorkerFactory) {
    fun getConfiguration(): Configuration {
        return Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()
    }
}
