package app.smallthings.email.app.common

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Process
import androidx.lifecycle.ProcessLifecycleOwner
import app.smallthings.email.compat.html.cleaner.RenderedMessageCache
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.feature.widget.message.list.MessageListWidgetManager
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.legacy.Core
import app.smallthings.email.legacy.LegacyMail
import app.smallthings.email.legacy.MessagingListenerProvider
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.job.WorkManagerConfigurationProvider
import app.smallthings.email.legacy.notification.NotificationChannelManager
import app.smallthings.email.legacy.ui.base.AppLanguageManager
import app.smallthings.email.legacy.ui.base.extensions.currentLocale
import app.smallthings.email.legacy.ui.settings.general.StorageQuotaMaintenance
import app.smallthings.email.legacy.ui.settings.general.TemporaryPreviewQuota
import app.smallthings.email.legacy.view.initializeReaderImageStore
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import app.smallthings.email.app.common.feature.LoggerLifecycleObserver
import net.openid.appauth.internal.PrivacyLogControl
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.logging.internal.SyncDebugCapture
import app.smallthings.email.core.ui.theme.manager.ThemeManager
import app.smallthings.email.legacy.logging.Log
import org.koin.android.ext.android.getKoin
import org.koin.android.ext.android.inject
import org.koin.core.module.Module
import androidx.work.Configuration as WorkManagerConfiguration

private const val TAG = "BaseApplication"

abstract class BaseApplication : Application(), WorkManagerConfiguration.Provider {

    private val messagingController: MessagingController by inject()
    private val messagingListenerProvider: MessagingListenerProvider by inject()
    private val themeManager: ThemeManager by inject()
    private val appLanguageManager: AppLanguageManager by inject()
    private val notificationChannelManager: NotificationChannelManager by inject()
    private val messageListWidgetManager: MessageListWidgetManager by inject()
    private val workManagerConfigurationProvider: WorkManagerConfigurationProvider by inject()
    protected val logger: Logger by inject()
    private val syncDebugCapture: SyncDebugCapture by inject()

    private val appCoroutineScope: CoroutineScope = MainScope()
    private var appLanguageManagerInitialized = false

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
        initializeAppLanguage()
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
        Thread.setDefaultUncaughtExceptionHandler(ExceptionHandler(originalHandler, logger, syncDebugCapture::ifRecordingWasEnabled))

        ProcessLifecycleOwner.get().lifecycle.addObserver(LoggerLifecycleObserver(syncDebugCapture::ifRecordingWasEnabled))
    }

    abstract fun provideAppModule(): Module

    private fun initializeAppLanguage() {
        appLanguageManager.init()
        applyOverrideLocaleToConfiguration()
        appLanguageManagerInitialized = true
        listenForAppLanguageChanges()
    }

    private fun applyOverrideLocaleToConfiguration() {
        appLanguageManager.getOverrideLocale()?.let { overrideLocale ->
            updateConfigurationWithLocale(superResources.configuration, overrideLocale)
        }
    }

    private fun listenForAppLanguageChanges() {
        appLanguageManager.overrideLocale
            .drop(1) // We already applied the initial value
            .onEach { overrideLocale ->
                val locale = overrideLocale ?: Locale.getDefault()
                updateConfigurationWithLocale(superResources.configuration, locale)
            }
            .launchIn(appCoroutineScope)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        ReaderHtmlCache.shared.clear()
    }

    @Deprecated("Legacy Android memory callback")
    override fun onLowMemory() {
        super.onLowMemory()
        ReaderHtmlCache.shared.clear()
    }

    override fun onConfigurationChanged(newConfiguration: Configuration) {
        ReaderHtmlCache.shared.clear()
        applyOverrideLocaleToConfiguration()
        super.onConfigurationChanged(superResources.configuration)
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

    private fun updateConfigurationWithLocale(configuration: Configuration, locale: Locale) {
        Log.d(TAG, "Updating application configuration with locale '$locale'")

        val newConfiguration = Configuration(configuration).apply {
            currentLocale = locale
        }

        @Suppress("DEPRECATION")
        superResources.updateConfiguration(newConfiguration, superResources.displayMetrics)
    }

    private val superResources: Resources
        get() = super.getResources()

    // Creating a WebView instance triggers something that will cause the configuration of the Application's Resources
    // instance to be reset to the default, i.e. not containing our locale override. Unfortunately, we're not notified
    // about this event. So we're checking each time someone asks for the Resources instance whether we need to change
    // the configuration again. Luckily, right now (Android 11), the platform is calling this method right after
    // resetting the configuration.
    override fun getResources(): Resources {
        val resources = super.getResources()

        if (appLanguageManagerInitialized) {
            appLanguageManager.getOverrideLocale()?.let { overrideLocale ->
                if (resources.configuration.currentLocale != overrideLocale) {
                    Log.w(TAG, "Resources configuration was reset. Re-applying locale override.")
                    appLanguageManager.applyOverrideLocale()
                    applyOverrideLocaleToConfiguration()
                }
            }
        }

        return resources
    }

    private fun updateNotificationChannelsOnAppLanguageChanges() {
        appLanguageManager.appLocale
            .distinctUntilChanged()
            .onEach { notificationChannelManager.updateChannels() }
            .launchIn(appCoroutineScope)
    }

    override val workManagerConfiguration: WorkManagerConfiguration
        get() = workManagerConfigurationProvider.getConfiguration()
}
