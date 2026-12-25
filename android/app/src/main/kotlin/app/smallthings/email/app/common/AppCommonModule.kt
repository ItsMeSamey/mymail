package app.smallthings.email.app.common

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Process
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.work.Configuration as WorkManagerConfiguration
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.app.common.account.appCommonAccountModule
import app.smallthings.email.app.common.activity.DefaultActivityProvider
import app.smallthings.email.app.common.appConfig.AndroidPlatformConfigProvider
import app.smallthings.email.app.common.core.appCommonCoreModule
import app.smallthings.email.app.common.feature.LoggerLifecycleObserver
import app.smallthings.email.app.common.feature.appCommonFeatureModule
import app.smallthings.email.app.common.startup.StartupRouter
import app.smallthings.email.app.common.startup.appCommonStartupModule
import app.smallthings.email.app.composition.appCompositionModule
import app.smallthings.email.compat.feature.widget.message.list.MessageListWidgetManager
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.html.cleaner.RenderedMessageCache
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.common.activity.ActivityProvider
import app.smallthings.email.core.common.appConfig.PlatformConfigProvider
import app.smallthings.email.core.featureflag.provider.CatalogFeatureFlagProvider
import app.smallthings.email.core.featureflag.provider.evaluator.MultiFeatureFlagProviderEvaluator
import app.smallthings.email.core.logging.DebugLogConfigurator
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.legacy.Core
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.MessagingListenerProvider
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.job.WorkManagerConfigurationProvider
import app.smallthings.email.legacy.legacyCommonAppModules
import app.smallthings.email.legacy.legacyCoreModule
import app.smallthings.email.legacy.legacyUiModules
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.notification.NotificationChannelManager
import app.smallthings.email.legacy.ui.base.AppLanguageManager
import app.smallthings.email.legacy.ui.base.BaseActivity
import app.smallthings.email.legacy.ui.settings.general.StorageQuotaMaintenance
import app.smallthings.email.legacy.ui.settings.general.TemporaryPreviewQuota
import app.smallthings.email.legacy.view.initializeReaderImageStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import net.openid.appauth.internal.PrivacyLogControl
import net.thunderbird.components.core.logging.Logger
import org.koin.android.ext.android.getKoin
import org.koin.android.ext.android.inject
import org.koin.android.ext.koin.androidApplication
import org.koin.core.module.Module
import org.koin.dsl.module
import org.smallthingz.ui.NativeWindowBackdrop

val appCommonModule: Module = module {
    includes(legacyCommonAppModules)
    includes(legacyCoreModule)
    includes(legacyUiModules)

    includes(
        appCompositionModule,
        appCommonAccountModule,
        appCommonCoreModule,
        appCommonFeatureModule,
        appCommonStartupModule,
    )

    single<PlatformConfigProvider> { AndroidPlatformConfigProvider() }
    single<ActivityProvider>(createdAtStart = true) {
        DefaultActivityProvider(
            application = androidApplication(),
            logger = get(),
        )
    }
}

abstract class BaseApplication : Application(), WorkManagerConfiguration.Provider {

    private val messagingController: MessagingController by inject()
    private val messagingListenerProvider: MessagingListenerProvider by inject()
    private val themeManager: ThemeManager by inject()
    private val appLanguageManager: AppLanguageManager by inject()
    private val notificationChannelManager: NotificationChannelManager by inject()
    private val messageListWidgetManager: MessageListWidgetManager by inject()
    private val workManagerConfigurationProvider: WorkManagerConfigurationProvider by inject()
    protected val logger: Logger by inject()

    private val appCoroutineScope: CoroutineScope = MainScope()

    override fun attachBaseContext(base: Context?) {
        PrivacyLogControl.install()
        Core.earlyInit()

        // Start Koin early so it is ready by the time content providers are initialized.
        DI.start(this, listOf(provideAppModule()))
        Log.logger = logger

        super.attachBaseContext(base)
    }

    override fun onCreate() {
        super.onCreate()

        LegacyMail.init()
        Core.init(this)
        appLanguageManager.init()
        updateNotificationChannelsOnAppLanguageChanges()
        themeManager.init()
        initializeReaderImageStore(this)
        RenderedMessageCache.start(this, { getKoin().get() }) {
            getKoin().get<LegacyAccountManager>().findAll().mapTo(mutableSetOf()) { it.id.toString() }
        }
        StorageQuotaMaintenance.start(appCoroutineScope, { getKoin().get() },
            previews = { TemporaryPreviewQuota(cacheDir) }) { getKoin().get() }
        messageListWidgetManager.init()

        messagingListenerProvider.listeners.forEach { listener ->
            messagingController.addListener(listener)
        }
        val originalHandler = Thread.getDefaultUncaughtExceptionHandler()
        val debugLogging = if (BuildConfig.FEATURE_DEBUG) getKoin().get<DebugLogConfigurator>() else null
        Thread.setDefaultUncaughtExceptionHandler(ExceptionHandler(originalHandler, logger, debugLogging))
        if (debugLogging != null) {
            ProcessLifecycleOwner.get().lifecycle.addObserver(LoggerLifecycleObserver(debugLogging))
        }
    }

    abstract fun provideAppModule(): Module

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            NativeWindowBackdrop.releaseHiddenGrain()
        }
        ReaderHtmlCache.shared.clear()
    }

    @Deprecated("Legacy Android memory callback")
    override fun onLowMemory() {
        super.onLowMemory()
        ReaderHtmlCache.shared.clear()
    }

    override fun onConfigurationChanged(newConfiguration: Configuration) {
        ReaderHtmlCache.shared.clear()
        super.onConfigurationChanged(newConfiguration)
        appLanguageManager.onConfigurationChanged()
        refreshWidgetAppearances()
    }

    /** Reuse each owned provider's update contract after Android has refreshed our resources. */
    private fun refreshWidgetAppearances() {
        val manager = AppWidgetManager.getInstance(this)
        for (info in manager.getInstalledProvidersForPackage(packageName, Process.myUserHandle())) {
            val ids = manager.getAppWidgetIds(info.provider)
            if (ids.isNotEmpty()) {
                sendBroadcast(Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).apply {
                    component = info.provider
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                })
            }
        }
    }

    private fun updateNotificationChannelsOnAppLanguageChanges() {
        appLanguageManager.resourceLocales
            .onEach { notificationChannelManager.updateChannels() }
            .launchIn(appCoroutineScope)
    }

    override val workManagerConfiguration: WorkManagerConfiguration
        get() = workManagerConfigurationProvider.getConfiguration()
}

class MainActivity : BaseActivity() {

    private val startupRouter: StartupRouter by inject()
    private val featureFlagProvider: MultiFeatureFlagProviderEvaluator by inject()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        var ready = false
        splashScreen.setKeepOnScreenCondition { !ready }
        lifecycleScope.launch {
            featureFlagProvider.state.first { it == CatalogFeatureFlagProvider.State.Resolved }
            ready = true
            startupRouter.routeToNextScreen(this@MainActivity)
            finish()
        }
    }
}
