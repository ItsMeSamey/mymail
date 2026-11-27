package app.smallthings.email.legacy.ui.settings

import android.content.Context
import app.smallthings.email.feature.mcp.api.McpAppSettings
import app.smallthings.email.legacy.helper.NamedThreadFactory
import app.smallthings.email.legacy.job.LegacyMailJobManager
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsDataStoreFactory
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsViewModel
import app.smallthings.email.legacy.ui.settings.account.getSystemVibrator
import app.smallthings.email.legacy.ui.settings.export.SettingsExportViewModel
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsDataStore
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsViewModel
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.named
import org.koin.dsl.module

val settingsUiModule = module {
    factory<McpAppSettings> {
        LegacyMcpAppSettings(
            general = { get<GeneralSettingsDataStore>() },
            accounts = get(),
            factory = get(),
            resources = get<Context>().resources,
        )
    }
    viewModel { SettingsViewModel(accountManager = get(), saveExecutor = get<ExecutorService>(named("SaveSettingsExecutorService"))) }

    viewModel {
        GeneralSettingsViewModel(
            logcatExporter = get(),
            syncDebugLogExporter = get(),
        )
    }
    factory {
        GeneralSettingsDataStore(
            appLanguageManager = get(),
            generalSettingsManager = get(),
            displayCoreSettings = get(),
            interactionOwner = get(),
        )
    }
    single(named("SaveSettingsExecutorService")) {
        Executors.newSingleThreadExecutor(NamedThreadFactory("SaveSettings"))
    }

    viewModel { AccountSettingsViewModel(get(), get(), get()) }
    single {
        AccountSettingsDataStoreFactory(
            accountManager = get(),
            jobManager = lazy { get<LegacyMailJobManager>() },
            executorService = get(named("SaveSettingsExecutorService")),
            notificationChannelManager = get(),
            notificationController = get(),
            messagingController = get(),
            logger = get(),
        )
    }
    factory { getSystemVibrator(context = get()) }

    viewModel {
        SettingsExportViewModel(
            accountManager = get(),
            settingsExporter = get(),
            logger = get(),
        )
    }
}
