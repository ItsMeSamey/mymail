package app.smallthings.email.legacy.ui.settings

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.navigation.NavController
import app.smallthings.email.android.R
import app.smallthings.email.feature.mcp.api.McpAppSettings
import app.smallthings.email.legacy.helper.NamedThreadFactory
import app.smallthings.email.legacy.job.LegacyMailJobManager
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.base.extensions.findNavController
import app.smallthings.email.legacy.ui.navigation.bindNativeActionBarToNavigation
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsDataStoreFactory
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsViewModel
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
            generalSettingsManager = get(),
            displayCoreSettings = get(),
            interactionOwner = get(),
        )
    }
    single(named("SaveSettingsExecutorService")) {
        Executors.newSingleThreadExecutor(NamedThreadFactory("SaveSettings"))
    }

    viewModel { AccountSettingsViewModel(get(), get()) }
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
    viewModel {
        SettingsExportViewModel(
            accountManager = get(),
            settingsExporter = get(),
            logger = get(),
        )
    }
}

class SettingsActivity : BaseActivity() {
    private lateinit var navController: NavController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setLayout(R.layout.activity_settings)

        initializeActionBar()
    }

    private fun initializeActionBar() {
        navController = findNavController(R.id.nav_host_fragment)
        bindNativeActionBarToNavigation(navController)
    }

    override fun onSupportNavigateUp(): Boolean {
        return navController.navigateUp() || super.onSupportNavigateUp() || finishActivity()
    }

    private fun finishActivity(): Boolean {
        finish()
        return true
    }

    companion object {
        @JvmStatic
        fun launch(activity: Activity) {
            activity.startActivity(getIntent(activity))
        }

        internal fun getIntent(context: Context): Intent = Intent(context, SettingsActivity::class.java)
    }
}
