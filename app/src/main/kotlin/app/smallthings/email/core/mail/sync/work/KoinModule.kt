package app.smallthings.email.legacy.job

import android.content.Context
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import app.smallthings.email.core.android.account.AccountMailSyncScheduler
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import kotlin.time.ExperimentalTime
import net.thunderbird.components.core.logging.Logger
import org.koin.core.qualifier.named
import org.koin.dsl.module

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
