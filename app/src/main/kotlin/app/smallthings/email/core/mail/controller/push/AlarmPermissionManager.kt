package app.smallthings.email.legacy.controller.push

import android.app.AlarmManager
import android.content.Context
import android.os.Build
import android.provider.Settings
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFolderTrackingRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.PushFoldersQueryRepository
import app.smallthings.email.legacy.backend.BackendManager
import app.smallthings.email.legacy.controller.MessagingController
import net.thunderbird.components.core.logging.Logger

/**
 * Checks whether the app can schedule exact alarms.
 */
internal interface AlarmPermissionManager {
    /**
     * Checks whether the app can schedule exact alarms.
     *
     * If this method returns `false`, the app has to request the permission to schedule exact alarms. See
     * [Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM].
     */
    fun canScheduleExactAlarms(): Boolean

    /**
     * Register a listener to be notified when the app was granted the permission to schedule exact alarms.
     */
    fun registerListener(listener: AlarmPermissionListener)

    /**
     * Unregister the listener registered via [registerListener].
     */
    fun unregisterListener()
}

/**
 * Factory method to create an Android API-specific instance of [AlarmPermissionManager].
 */
internal fun AlarmPermissionManager(context: Context, alarmManager: AlarmManager): AlarmPermissionManager {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        AlarmPermissionManagerApi31(context, alarmManager)
    } else {
        AlarmPermissionManagerApi21()
    }
}

/**
 * Listener that can be notified when the app was granted the permission to schedule exact alarms.
 *
 * Note: Currently Android stops (and potentially restarts) the app when the permission is revoked. So there's no
 * callback mechanism for the permission revocation case.
 */
internal fun interface AlarmPermissionListener {
    fun onAlarmPermissionGranted()
}

internal class AccountPushControllerFactory(
    private val backendManager: BackendManager,
    private val messagingController: MessagingController,
    private val pushFolderTrackingRepository: PushFolderTrackingRepository,
    private val pushFoldersQueryRepository: PushFoldersQueryRepository,
    private val logger: Logger,
) {
    fun create(accountId: AccountId): AccountPushController {
        return AccountPushController(
            backendManager,
            pushFoldersQueryRepository,
            backendPusherCallback = AccountBackendPusherCallback(
                messagingController = messagingController,
                pushFolderTrackingRepository = pushFolderTrackingRepository,
                accountId = accountId,
                logger = logger,
            ),
            accountId = accountId,
            logger = logger,
        )
    }
}

/**
 * On Android versions prior to 12 there's no permission to limit an app's ability to schedule exact alarms.
 */
internal class AlarmPermissionManagerApi21 : AlarmPermissionManager {
    override fun canScheduleExactAlarms(): Boolean {
        return true
    }

    override fun registerListener(listener: AlarmPermissionListener) = Unit

    override fun unregisterListener() = Unit
}
