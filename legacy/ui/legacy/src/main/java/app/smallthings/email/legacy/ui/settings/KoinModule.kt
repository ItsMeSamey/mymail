package app.smallthings.email.legacy.ui.settings

import app.smallthings.email.legacy.helper.NamedThreadFactory
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsDataStoreFactory
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsViewModel
import app.smallthings.email.legacy.ui.settings.account.getSystemVibrator
import app.smallthings.email.legacy.ui.settings.export.AndroidRealtimeMeasurer
import app.smallthings.email.legacy.ui.settings.export.RealtimeMeasurer
import app.smallthings.email.legacy.ui.settings.export.SettingsExportViewModel
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsDataStore
import app.smallthings.email.legacy.ui.settings.general.GeneralSettingsViewModel
import java.util.concurrent.Executors
import org.koin.core.module.dsl.viewModel
import org.koin.core.qualifier.named
import org.koin.dsl.module

val settingsUiModule = module {
    viewModel { SettingsViewModel(accountManager = get()) }

    viewModel {
        GeneralSettingsViewModel(
            logcatExporter = get(),
            syncDebugLogExporter = get(),
        )
    }
    factory {
        GeneralSettingsDataStore(
            jobManager = get(),
            appLanguageManager = get(),
            generalSettingsManager = get(),
            clientIdPreferenceManager = get(),
        )
    }
    single(named("SaveSettingsExecutorService")) {
        Executors.newSingleThreadExecutor(NamedThreadFactory("SaveSettings"))
    }

    viewModel { AccountSettingsViewModel(get(), get(), get()) }
    single {
        AccountSettingsDataStoreFactory(
            accountManager = get(),
            jobManager = get(),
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
            realtimeMeasurer = get(),
        )
    }

    single<RealtimeMeasurer>{ AndroidRealtimeMeasurer() }

}
