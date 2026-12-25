package app.smallthings.email.legacy.notification

import android.app.Notification
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.exception.rootCauseMessage
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.LockScreenNotificationVisibility
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.notification.NotificationSettings
import app.smallthings.email.feature.notification.NotificationVibration
import app.smallthings.email.feature.notification.VibratePattern
import app.smallthings.email.legacy.controller.MessageReferenceHelper
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.OutboxDeliveryException

internal const val ACTION_MARK_AS_READ = "ACTION_MARK_AS_READ"
internal const val ACTION_DELETE = "ACTION_DELETE"
internal const val ACTION_ARCHIVE = "ACTION_ARCHIVE"
internal const val ACTION_SPAM = "ACTION_SPAM"
internal const val ACTION_STAR = "ACTION_STAR"
internal const val ACTION_DISMISS = "ACTION_DISMISS"
internal const val EXTRA_ACCOUNT_UUID = "accountUuid"
internal const val EXTRA_MESSAGE_REFERENCE = "messageReference"
internal const val EXTRA_MESSAGE_REFERENCES = "messageReferences"

object NotificationActionIntents {
    fun createMarkMessageAsReadIntent(context: Context, messageReference: MessageReference): Intent {
        return Intent(context, NotificationActionService::class.java).apply {
            action = ACTION_MARK_AS_READ
            putExtra(EXTRA_ACCOUNT_UUID, messageReference.accountId.toString())
            putExtra(EXTRA_MESSAGE_REFERENCES, arrayListOf(messageReference.toIdentityString()))
        }
    }

    fun createMarkAllAsReadIntent(
        context: Context,
        accountId: AccountId,
        messageReferences: List<MessageReference>,
    ): Intent {
        return Intent(context, NotificationActionService::class.java).apply {
            action = ACTION_MARK_AS_READ
            putExtra(EXTRA_ACCOUNT_UUID, accountId.toString())
            putExtra(
                EXTRA_MESSAGE_REFERENCES,
                MessageReferenceHelper.toMessageReferenceStringList(messageReferences),
            )
        }
    }

    fun createDismissMessageIntent(context: Context, messageReference: MessageReference): Intent {
        return Intent(context, NotificationActionService::class.java).apply {
            action = ACTION_DISMISS
            putExtra(EXTRA_ACCOUNT_UUID, messageReference.accountId.toString())
            putExtra(EXTRA_MESSAGE_REFERENCE, messageReference.toIdentityString())
        }
    }

    fun createDismissAllMessagesIntent(context: Context, accountId: AccountId): Intent {
        return Intent(context, NotificationActionService::class.java).apply {
            action = ACTION_DISMISS
            putExtra(EXTRA_ACCOUNT_UUID, accountId.toString())
        }
    }

    fun createDeleteMessageIntent(context: Context, messageReference: MessageReference): Intent {
        return Intent(context, NotificationActionService::class.java).apply {
            action = ACTION_DELETE
            putExtra(EXTRA_ACCOUNT_UUID, messageReference.accountId.toString())
            putExtra(EXTRA_MESSAGE_REFERENCES, arrayListOf(messageReference.toIdentityString()))
        }
    }

    fun createDeleteAllMessagesIntent(
        context: Context,
        accountId: AccountId,
        messageReferences: List<MessageReference>,
    ): Intent {
        return Intent(context, NotificationActionService::class.java).apply {
            action = ACTION_DELETE
            putExtra(EXTRA_ACCOUNT_UUID, accountId.toString())
            putExtra(
                EXTRA_MESSAGE_REFERENCES,
                MessageReferenceHelper.toMessageReferenceStringList(messageReferences),
            )
        }
    }

    fun createArchiveMessageIntent(context: Context, messageReference: MessageReference): Intent {
        return Intent(context, NotificationActionService::class.java).apply {
            action = ACTION_ARCHIVE
            putExtra(EXTRA_ACCOUNT_UUID, messageReference.accountId.toString())
            putExtra(EXTRA_MESSAGE_REFERENCES, arrayListOf(messageReference.toIdentityString()))
        }
    }

    fun createArchiveAllIntent(
        context: Context,
        accountId: AccountId,
        messageReferences: List<MessageReference>,
    ): Intent {
        return Intent(context, NotificationActionService::class.java).apply {
            action = ACTION_ARCHIVE
            putExtra(EXTRA_ACCOUNT_UUID, accountId.toString())
            putExtra(
                EXTRA_MESSAGE_REFERENCES,
                MessageReferenceHelper.toMessageReferenceStringList(messageReferences),
            )
        }
    }

    fun createMarkMessageAsSpamIntent(context: Context, messageReference: MessageReference): Intent {
        return Intent(context, NotificationActionService::class.java).apply {
            action = ACTION_SPAM
            putExtra(EXTRA_ACCOUNT_UUID, messageReference.accountId.toString())
            putExtra(EXTRA_MESSAGE_REFERENCE, messageReference.toIdentityString())
        }
    }

    fun createMarkMessageAsStarIntent(context: Context, messageReference: MessageReference): Intent {
        return Intent(context, NotificationActionService::class.java).apply {
            action = ACTION_STAR
            putExtra(EXTRA_ACCOUNT_UUID, messageReference.accountId.toString())
            putExtra(EXTRA_MESSAGE_REFERENCES, arrayListOf(messageReference.toIdentityString()))
        }
    }
}

internal object NotificationIds {
    const val PUSH_NOTIFICATION_ID = 1
    const val BACKGROUND_WORK_NOTIFICATION_ID = 2

    // Set once for the process, never crossing JNI for a notification or account number.
    private val layout: IntArray by lazy {
        MailNativeLibrary.load()
        layoutV1().also { check(it.size == 3 + AccountNotificationKind.entries.size) }
    }

    val maxActive: Int get() = layout[2]

    /** Validate before looking up (or remembering) an account number. */
    fun offset(kind: AccountNotificationKind, index: Int?): Int {
        val packet = layout
        val rule = packet[3 + kind.ordinal]
        if (rule >= 0) {
            require(index == null) { "Only SingleMessage notifications have an index" }
            return rule
        }
        val slot = requireNotNull(index) { "SingleMessage notification requires an index" }
        require(slot in 0 until packet[2]) { "Invalid index: $slot" }
        return rule.inv() + slot
    }

    fun signedId(accountNumber: Int, offset: Int): Int {
        val packet = layout
        return packet[0] + accountNumber * packet[1] + offset
    }

    fun getNewMailSummaryNotificationId(accountNumber: Int): Int =
        signedId(accountNumber, offset(AccountNotificationKind.NewMailSummary, null))

    fun getAllMessageNotificationIds(accountNumber: Int): List<Int> {
        val start = signedId(accountNumber, offset(AccountNotificationKind.SingleMessage, 0))
        val summary = getNewMailSummaryNotificationId(accountNumber)
        val active = maxActive
        return List(active + 1) { if (it < active) start + it else summary }
    }

    private external fun layoutV1(): IntArray
}

internal class NotificationRepository(
    private val notificationStoreProvider: NotificationStoreProvider,
    private val notificationMessageProvider: NotificationMessageProvider,
    private val notificationContentCreator: NotificationContentCreator,
    private val generalSettingsManager: GeneralSettingsManager,
    private val notificationDataStore: NotificationDataStore,
    private val accountManager: LegacyAccountManager,
) {
    private val lockScreenNotificationVisibility: LockScreenNotificationVisibility
        get() = generalSettingsManager.getConfig().notification.lockScreenNotificationVisibility

    @Synchronized
    fun restoreNotifications(accountId: AccountId): NotificationData? {
        if (notificationDataStore.isAccountInitialized(accountId)) return null

        return accountManager.findById(accountId)?.let { account ->
            val activeNotifications = mutableListOf<NotificationHolder>()
            val inactiveNotifications = mutableListOf<InactiveNotificationHolder>()

            for (notificationMessage in notificationMessageProvider.getNotificationMessages(accountId)) {
                val isFromSelf = account.isAnIdentity(notificationMessage.message.from)
                val content = notificationContentCreator.createFromMessage(notificationMessage.message, isFromSelf)
                val notificationId = notificationMessage.notificationId
                if (notificationId != null) {
                    activeNotifications.add(NotificationHolder(notificationId, notificationMessage.timestamp, content))
                } else {
                    inactiveNotifications.add(InactiveNotificationHolder(notificationMessage.timestamp, content))
                }
            }

            notificationDataStore.initializeAccount(
                accountId,
                activeNotifications,
                inactiveNotifications,
                lockScreenNotificationVisibility,
            )?.takeIf { it.activeNotifications.isNotEmpty() }
        }
    }

    @Synchronized
    fun addNotification(
        accountId: AccountId,
        content: NotificationContent,
        timestamp: Long,
    ): AddNotificationResult? {
        val store = restoredStore(accountId) ?: return null

        return notificationDataStore.addNotification(accountId, content, timestamp)?.takeIf { result ->
            persist(accountId) { store.persistNotificationChanges(result.notificationStoreOperations, true) }
        }
    }

    @Synchronized
    fun removeNotifications(
        accountId: AccountId,
        clearNewMessageState: Boolean = true,
        selector: (List<MessageReference>) -> List<MessageReference>,
    ): RemoveNotificationsResult? {
        val store = restoredStore(accountId) ?: return null

        return notificationDataStore.removeNotifications(accountId, { plan ->
            persist(accountId) { store.persistRemoval(clearNewMessageState, plan) }
        }, selector)
    }

    @Synchronized
    fun clearNotifications(accountId: AccountId, clearNewMessageState: Boolean): Boolean {
        val store = notificationStoreProvider.getNotificationStore(accountId)
        notificationDataStore.clearNotifications(accountId)
        return persist(accountId) { store.clearNotifications(clearNewMessageState) }
    }

    // Opening a store can create a database. Do not resurrect a removed account
    // or open a writer for a rejected snapshot. Resolve it before mutating RAM.
    private fun restoredStore(accountId: AccountId): NotificationStore? {
        restoreNotifications(accountId)
        if (!notificationDataStore.isAccountInitialized(accountId) || accountManager.findById(accountId)?.id != accountId) {
            return null
        }
        return notificationStoreProvider.getNotificationStore(accountId)
    }

    private inline fun persist(accountId: AccountId, write: () -> Boolean): Boolean {
        var committed = false
        try {
            committed = write()
            return committed
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } finally {
            if (!committed) notificationDataStore.clearNotifications(accountId)
        }
    }
}

/**
 * Update accounts with notification settings read from their "Messages" `NotificationChannel`.
 */
class NotificationSettingsUpdater(
    private val notificationChannelManager: NotificationChannelManager,
    private val notificationConfigurationConverter: NotificationConfigurationConverter,
    private val accountManager: LegacyAccountManager,
) {
    fun updateNotificationSettings(accountUuids: Collection<String>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        accountUuids
            .mapNotNull { accountUuid -> accountManager.findById(AccountIdFactory.of(accountUuid)) }
            .forEach { account ->
                val notificationSettings = updateNotificationSettings(account)
                if (notificationSettings != null && notificationSettings != account.notificationSettings) {
                    accountManager.updateSync(account.id) { it.copy(notificationSettings = notificationSettings) }
                }
            }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    fun updateNotificationSettings(account: LegacyAccount): NotificationSettings? {
        val notificationConfiguration = notificationChannelManager.getNotificationConfiguration(
            account.id,
            account.messagesNotificationChannelVersion,
        ) ?: return null
        return notificationConfigurationConverter.convert(account, notificationConfiguration)
    }
}

sealed interface NotificationStoreOperation {
    val messageReference: MessageReference
    val notificationId: Int?
    val timestamp: Long

    data class Add(
        override val messageReference: MessageReference,
        override val notificationId: Int,
        override val timestamp: Long,
    ) : NotificationStoreOperation

    data class Remove(
        override val messageReference: MessageReference,
        override val notificationId: Int?,
        override val timestamp: Long,
        val stale: Boolean = false,
    ) : NotificationStoreOperation

    data class ChangeToInactive(
        override val messageReference: MessageReference,
        override val notificationId: Int,
        override val timestamp: Long,
    ) : NotificationStoreOperation

    data class ChangeToActive(
        override val messageReference: MessageReference,
        override val notificationId: Int,
        override val timestamp: Long,
    ) : NotificationStoreOperation
}

interface NotificationStrategy {

    fun shouldNotifyForMessage(
        accountId: AccountId,
        localFolder: LocalFolder,
        message: LocalMessage,
        isOldMessage: Boolean,
    ): Boolean
}

/**
 * Converts the vibration values read from a `NotificationChannel` into [NotificationVibration].
 */
class NotificationVibrationDecoder {
    fun decode(
        isVibrationEnabled: Boolean,
        systemPattern: List<Long>?,
    ): NotificationVibration {
        if (systemPattern == null || systemPattern.size < 2 || systemPattern.size % 2 != 0) {
            return NotificationVibration(
                isVibrationEnabled,
                VibratePattern.Default,
                repeatCount = 1,
            )
        }

        val systemPatternArray = systemPattern.toLongArray()
        val repeatCount = systemPattern.size / 2
        val pattern = VibratePattern.entries
            .firstOrNull { vibratePattern ->
                val testPattern = NotificationVibration.getSystemPattern(
                    vibratePattern,
                    repeatCount,
                )

                testPattern.contentEquals(systemPatternArray)
            } ?: VibratePattern.Default

        return NotificationVibration(isVibrationEnabled, pattern, repeatCount)
    }
}

class RealBackgroundWorkNotificationController(
    private val context: Context,
    private val resourceProvider: NotificationResourceProvider,
    private val notificationChannelManager: NotificationChannelManager,
) : BackgroundWorkNotificationController {
    override val notificationId = NotificationIds.BACKGROUND_WORK_NOTIFICATION_ID

    override fun createNotification(text: String): Notification {
        val notificationChannel = notificationChannelManager.miscellaneousChannelId

        return NotificationCompat.Builder(context, notificationChannel)
            .setSmallIcon(resourceProvider.iconBackgroundWorkNotification)
            .setContentTitle(text)
            .setOngoing(true)
            .setNotificationSilent()
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_NONE)
            .setLocalOnly(true)
            .setShowWhen(false)
            .build()
    }
}

internal class SendFailedNotificationController(
    private val notificationHelper: NotificationHelper,
    private val actionBuilder: NotificationActionCreator,
    private val resourceProvider: NotificationResourceProvider,
    private val generalSettingsManager: GeneralSettingsManager,
    private val outboxFolderManager: OutboxFolderManager,
    private val accountManager: LegacyAccountManager,
    private val notificationIdRegistry: AccountNotificationIdRegistry,
) {
    fun showSendFailedNotification(accountId: AccountId, exception: Exception) {
        val account = accountManager.findById(accountId) ?: return
        val outboxStatus = (exception as? OutboxDeliveryException)?.status
        val title = if (outboxStatus != null) resourceProvider.outboxDeliveryTitle() else resourceProvider.sendFailedTitle()
        val text = outboxStatus?.let(resourceProvider::outboxDeliveryMessage) ?: exception.rootCauseMessage.orEmpty()

        val notificationId = getNotificationId(accountId)

        val pendingIntent = outboxFolderManager.getOutboxFolderIdSync(accountId).let { outboxFolderId ->
            if (outboxFolderId != -1L) {
                actionBuilder.createViewFolderPendingIntent(accountId, outboxFolderId)
            } else {
                actionBuilder.createViewFolderListPendingIntent(accountId)
            }
        }

        val notificationBuilder = notificationHelper
            .createNotificationBuilder(
                account.id,
                NotificationChannelManager.ChannelType.MISCELLANEOUS,
                account.messagesNotificationChannelVersion,
            )
            .setSmallIcon(resourceProvider.iconWarning)
            .setColor(account.profile.color)
            .setWhen(System.currentTimeMillis())
            .setAutoCancel(true)
            .setTicker(title)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pendingIntent)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPublicVersion(createLockScreenNotification(account, title))
            .setCategory(NotificationCompat.CATEGORY_ERROR)
            .setErrorAppearance()

        notificationHelper.notify(notificationId, notificationBuilder.build())
    }

    fun clearSendFailedNotification(accountId: AccountId) {
        val notificationId = getNotificationId(accountId)
        notificationManager.cancel(notificationId)
    }

    private fun getNotificationId(accountId: AccountId): Int {
        return notificationIdRegistry.getOrAllocate(accountId, AccountNotificationKind.SendFailed).value
    }

    private fun createLockScreenNotification(account: LegacyAccount, title: String): Notification {
        return notificationHelper
            .createNotificationBuilder(
                account.id, NotificationChannelManager.ChannelType.MISCELLANEOUS,
                account.messagesNotificationChannelVersion,
            )
            .setSmallIcon(resourceProvider.iconWarning)
            .setColor(account.profile.color)
            .setWhen(System.currentTimeMillis())
            .setContentTitle(title)
            .build()
    }

    private val notificationManager: NotificationManagerCompat
        get() = notificationHelper.getNotificationManager()
}
