package app.smallthings.email.legacy.notification

import android.app.Service
import android.content.Intent
import android.os.IBinder
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.controller.MessageReferenceHelper
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import kotlin.getValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import net.thunderbird.components.core.logging.Logger
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.preference.interaction.InteractionSettingsPreferenceManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import org.koin.android.ext.android.inject
import org.koin.core.qualifier.named

private const val TAG = "NotificationActionService"

class NotificationActionService : Service() {
    private val accountManager: LegacyAccountManager by inject()
    private val messagingController: MessagingController by inject()
    private val localStoreProvider: LocalStoreProvider by inject()
    private val coroutineScope: CoroutineScope by inject(named("AppCoroutineScope"))
    private val interactionPreferences: InteractionSettingsPreferenceManager by inject()
    private val logger: Logger by inject()
    private val interactionSettings get() = interactionPreferences.getConfig()

    override fun onStartCommand(intent: Intent, flags: Int, startId: Int): Int {
        logger.info(TAG) { "NotificationActionService started with startId = $startId" }

        startHandleCommand(intent, startId)

        return START_NOT_STICKY
    }

    private fun startHandleCommand(intent: Intent, startId: Int) {
        coroutineScope.launch(Dispatchers.IO) {
            handleCommand(intent)
            stopSelf(startId)
        }
    }

    private fun handleCommand(intent: Intent) {
        val rawId = intent.getStringExtra(EXTRA_ACCOUNT_UUID)
        val accountId = rawId?.let { rawId ->
            try {
                AccountIdFactory.of(rawId)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        if (accountId == null) {
            logger.warn(TAG) { "Missing or invalid account ID" }
            return
        }

        when (intent.action) {
            ACTION_MARK_AS_READ -> markMessagesAsRead(intent, accountId)
            ACTION_DELETE -> deleteMessages(intent)
            ACTION_ARCHIVE -> archiveMessages(intent)
            ACTION_SPAM -> if (!markMessageAsSpam(intent, accountId)) return
            ACTION_STAR -> markMessagesAsStarred(intent, accountId)
            ACTION_DISMISS -> logger.info(TAG) { "Notification dismissed for account: $accountId" }
        }

        cancelNotifications(intent, accountId)
    }

    override fun onBind(intent: Intent): IBinder? {
        return null
    }

    private fun markMessagesAsRead(intent: Intent, accountId: AccountId) {
        logger.info(TAG) { "NotificationActionService marking messages as read for account: $accountId" }

        val messageReferenceStrings = intent.getStringArrayListExtra(EXTRA_MESSAGE_REFERENCES)
        val messageReferences = MessageReferenceHelper.toMessageReferenceList(messageReferenceStrings)

        for (messageReference in messageReferences) {
            val folderId = messageReference.folderId
            val uid = messageReference.uid
            messagingController.setFlag(accountId, folderId, uid, Flag.SEEN, true)
        }
    }

    private fun deleteMessages(intent: Intent) {
        logger.info(TAG) { "NotificationActionService deleting messages" }

        val messageReferenceStrings = intent.getStringArrayListExtra(EXTRA_MESSAGE_REFERENCES)
        val messageReferences = MessageReferenceHelper.toMessageReferenceList(messageReferenceStrings)

        messagingController.deleteMessages(messageReferences)
    }

    private fun archiveMessages(intent: Intent) {
        logger.info(TAG) { "NotificationActionService archiving messages" }

        val messageReferenceStrings = intent.getStringArrayListExtra(EXTRA_MESSAGE_REFERENCES)
        val messageReferences = MessageReferenceHelper.toMessageReferenceList(messageReferenceStrings)

        messagingController.archiveMessages(messageReferences)
    }

    private fun markMessageAsSpam(intent: Intent, accountId: AccountId): Boolean {
        logger.info(TAG) { "NotificationActionService moving messages to spam for account: $accountId" }

        val messageReferenceString = intent.getStringExtra(EXTRA_MESSAGE_REFERENCE)
        val messageReference = MessageReference.parse(messageReferenceString)

        if (messageReference == null || messageReference.accountId != accountId) {
            logger.warn(TAG) { "Invalid notification message reference" }
            return false
        }

        val spamFolderId = accountManager.findById(accountId)?.spamFolderId
        if (spamFolderId == null) {
            logger.warn(TAG) { "No spam folder configured for notification action" }
            return false
        }

        if (interactionSettings.isConfirmSpam || !messagingController.isMoveCapable(accountId)) return false

        val spamFolderExists = try {
            localStoreProvider.getInstance(accountId).getFolder(spamFolderId).exists()
        } catch (_: MessagingException) {
            false
        }
        if (!spamFolderExists) {
            logger.warn(TAG) { "Spam folder unavailable for notification action" }
            return false
        }

        messagingController.moveMessage(accountId, messageReference.folderId, messageReference, spamFolderId)
        return true
    }

    private fun markMessagesAsStarred(intent: Intent, accountId: AccountId) {
        logger.info(TAG) { "NotificationActionService starring messages for account: $accountId" }

        val messageReferenceStrings = intent.getStringArrayListExtra(EXTRA_MESSAGE_REFERENCES)
        val messageReferences = MessageReferenceHelper.toMessageReferenceList(messageReferenceStrings)

        for (messageReference in messageReferences) {
            val folderId = messageReference.folderId
            val uid = messageReference.uid
            messagingController.setFlag(accountId, folderId, uid, Flag.FLAGGED, true)
        }
    }

    private fun cancelNotifications(intent: Intent, accountId: AccountId) {
        if (intent.hasExtra(EXTRA_MESSAGE_REFERENCE)) {
            val messageReferenceString = intent.getStringExtra(EXTRA_MESSAGE_REFERENCE)
            val messageReference = MessageReference.parse(messageReferenceString)

            if (messageReference != null) {
                messagingController.cancelNotificationForMessage(accountId, messageReference)
            } else {
                logger.warn(TAG) { "Invalid notification message reference" }
            }
        } else if (intent.hasExtra(EXTRA_MESSAGE_REFERENCES)) {
            val messageReferenceStrings = intent.getStringArrayListExtra(EXTRA_MESSAGE_REFERENCES)
            val messageReferences = MessageReferenceHelper.toMessageReferenceList(messageReferenceStrings)

            for (messageReference in messageReferences) {
                messagingController.cancelNotificationForMessage(accountId, messageReference)
            }
        } else {
            messagingController.cancelNotificationsForAccount(accountId)
        }
    }
}
