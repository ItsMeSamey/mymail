package app.smallthings.email.legacy

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.compat.feature.widget.message.list.messageListWidgetModule
import app.smallthings.email.compat.feature.widget.unread.UnreadWidgetUpdateListener
import app.smallthings.email.compat.feature.widget.unread.unreadWidgetModule
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.featureflag.FeatureFlagProvider
import app.smallthings.email.core.featureflag.provider.evaluator.MultiFeatureFlagProviderEvaluator
import app.smallthings.email.core.preference.storage.StoragePersister
import app.smallthings.email.legacy.account.newAccountModule
import app.smallthings.email.legacy.backends.backendsModule
import app.smallthings.email.legacy.controller.ControllerExtension
import app.smallthings.email.legacy.crypto.EncryptionExtractor
import app.smallthings.email.legacy.crypto.openpgp.OpenPgpEncryptionExtractor
import app.smallthings.email.legacy.job.LegacyMailJobManager
import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody
import app.smallthings.email.legacy.notification.NotificationController
import app.smallthings.email.legacy.notification.notificationModule
import app.smallthings.email.legacy.preferences.LegacyMailStoragePersister
import app.smallthings.email.legacy.resources.resourcesModule
import app.smallthings.email.legacy.storage.storageModule
import kotlin.getValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.qualifier.named
import org.koin.dsl.module

val legacyCommonAppModule = module {
    single<MessagingListenerProvider> {
        DefaultMessagingListenerProvider(
            listeners = listOf(
                get<UnreadWidgetUpdateListener>(),
            ),
        )
    }
    single(named("controllerExtensions")) { emptyList<ControllerExtension>() }
    single<EncryptionExtractor> { OpenPgpEncryptionExtractor.newInstance() }
    single<StoragePersister> {
        LegacyMailStoragePersister(get(), get())
    }
    single<FeatureFlagProvider> { get<MultiFeatureFlagProviderEvaluator>() }
}

val legacyCommonAppModules = listOf(
    legacyCommonAppModule,
    messageListWidgetModule,
    unreadWidgetModule,
    notificationModule,
    resourcesModule,
    backendsModule,
    storageModule,
    newAccountModule,
)

interface AppConfig {
    val componentsToDisable: List<Class<*>>
}

class DefaultAppConfig(
    override val componentsToDisable: List<Class<*>>,
) : AppConfig

object Core : KoinComponent {
    private val context: Context by inject()
    private val appConfig: AppConfig by inject()
    private val jobManager: LegacyMailJobManager by inject()
    private val appCoroutineScope: CoroutineScope by inject(named("AppCoroutineScope"))

    private val accountManager: LegacyAccountManager by inject()
    private val notificationController: NotificationController by inject()

    /**
     * This should be called from [Application.attachBaseContext()][android.app.Application.attachBaseContext] before
     * calling through to the super class's `attachBaseContext()` implementation and before initializing the dependency
     * injection library.
     */
    fun earlyInit() {
        if (BuildConfig.FEATURE_DEBUG) {
            enableStrictMode()
        }
    }

    fun init(context: Context) {
        BinaryTempFileBody.setTempDirectory(context.cacheDir)

        setServicesEnabled(context)

        restoreNotifications()
    }

    /**
     * Called throughout the application when the number of accounts has changed. This method
     * enables or disables the Compose activity, the boot receiver and the service based on
     * whether any accounts are configured.
     */
    @JvmStatic
    fun setServicesEnabled(context: Context) {
        reconcileServices(context.applicationContext, scheduleMailJobs = true)
    }

    fun setServicesEnabled() {
        setServicesEnabled(context)
    }

    fun reconcileComponentsAfterRemoval() {
        // The removal worker cleans up its own periodic work. Other accounts retain their requests.
        reconcileServices(context.applicationContext, scheduleMailJobs = false)
    }

    @Synchronized
    private fun reconcileServices(context: Context, scheduleMailJobs: Boolean) {
        val enabled = accountManager.findAll().isNotEmpty()
        val pm = context.packageManager

        for (clazz in appConfig.componentsToDisable) {
            val alreadyEnabled = pm.getComponentEnabledSetting(ComponentName(context, clazz)) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED

            if (enabled != alreadyEnabled) {
                pm.setComponentEnabledSetting(
                    ComponentName(context, clazz),
                    if (enabled) {
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    } else {
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    },
                    PackageManager.DONT_KILL_APP,
                )
            }
        }

        if (enabled && scheduleMailJobs) {
            jobManager.scheduleAllMailJobs()
        }
    }

    private fun restoreNotifications() {
        appCoroutineScope.launch(Dispatchers.IO) {
            val accountIds = accountManager.findAll().map { it.id }
            notificationController.restoreNewMailNotifications(accountIds)
        }
    }
}
