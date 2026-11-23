package app.smallthings.email.legacy.notification

import app.smallthings.email.compat.core.android.common.contact.ContactRepository
import app.smallthings.email.compat.legacy.di.DI
import app.smallthings.email.legacy.QuietTimeChecker
import app.smallthings.email.legacy.mail.LegacyMailLib
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.legacy.mailstore.LocalMessage
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.toEmailAddressOrNull
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.core.preference.notification.NotificationPreference
import app.smallthings.email.feature.account.AccountId

private const val TAG = "LegacyMailNotificationStrategy"

class LegacyMailNotificationStrategy(
    private val contactRepository: ContactRepository,
    private val generalSettingsManager: GeneralSettingsManager,
    private val accountManager: LegacyAccountManager,
) : NotificationStrategy {

    @Suppress("ReturnCount")
    override fun shouldNotifyForMessage(
        accountId: AccountId,
        localFolder: LocalFolder,
        message: LocalMessage,
        isOldMessage: Boolean,
    ): Boolean {
        val account = accountManager.findById(accountId) ?: return false

        if (!generalSettingsManager.getConfig().notification.isNotificationDuringQuietTimeEnabled &&
            generalSettingsManager.getConfig().notification.isQuietTime
        ) {
            Log.v(TAG, "No notification: Quiet time is active")
            return false
        }

        if (!account.isNotifyNewMail) {
            Log.v(TAG, "No notification: Notifications are disabled")
            return false
        }

        if (!localFolder.isVisible) {
            Log.v(TAG, "No notification: Message is in folder not being displayed")
            return false
        }

        if (!localFolder.isNotificationsEnabled) {
            Log.v(TAG, "No notification: Notifications are not enabled for this folder")
            return false
        }

        if (isOldMessage) {
            Log.v(TAG, "No notification: Message is old")
            return false
        }

        if (message.isSet(Flag.SEEN)) {
            Log.v(TAG, "No notification: Message is marked as read")
            return false
        }

        if (account.isIgnoreChatMessages && message.isChatMessage) {
            Log.v(TAG, "No notification: Notifications for chat messages are disabled")
            return false
        }

        if (!account.isNotifySelfNewMail && account.isAnIdentity(message.from)) {
            Log.v(TAG, "No notification: Notifications for messages from yourself are disabled")
            return false
        }

        if (account.isNotifyContactsMailOnly &&
            !contactRepository.hasAnyContactFor(message.from.asList().mapNotNull { it.address.toEmailAddressOrNull() })
        ) {
            Log.v(TAG, "No notification: Message is not from a known contact")
            return false
        }

        return true
    }

    private val Message.isChatMessage: Boolean
        get() = getHeader(LegacyMailLib.CHAT_HEADER).isNotEmpty()

    @OptIn(ExperimentalTime::class)
    private val NotificationPreference.isQuietTime: Boolean
        get() {
            if (!isQuietTimeEnabled) {
                return false
            }

            val clock = DI.get<Clock>()
            val quietTimeChecker = QuietTimeChecker(
                clock = clock,
                quietTimeStart = quietTimeStarts,
                quietTimeEnd = quietTimeEnds,
            )
            return quietTimeChecker.isQuietTime
        }
}
