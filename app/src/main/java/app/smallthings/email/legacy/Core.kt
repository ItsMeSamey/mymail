package app.smallthings.email.legacy

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import app.smallthings.email.android.BuildConfig
import app.smallthings.email.legacy.job.LegacyMailJobManager
import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody
import app.smallthings.email.legacy.notification.NotificationController
import kotlin.getValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import app.smallthings.email.core.android.account.LegacyAccountManager
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.qualifier.named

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
