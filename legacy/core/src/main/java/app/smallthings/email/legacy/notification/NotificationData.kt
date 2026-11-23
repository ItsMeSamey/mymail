package app.smallthings.email.legacy.notification

import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.preference.LockScreenNotificationVisibility

/**
 * Holds information about active and inactive new message notifications of an account.
 */
internal data class NotificationData(
    val account: LegacyAccount,
    val activeNotifications: List<NotificationHolder>,
    val inactiveNotifications: List<InactiveNotificationHolder>,
    val lockScreenNotificationVisibility: LockScreenNotificationVisibility,
) {
    val newMessagesCount: Int
        get() = activeNotifications.size + inactiveNotifications.size

    val isSingleMessageNotification: Boolean
        get() = activeNotifications.size == 1

    val messageReferences: List<MessageReference>
        get() {
            return buildList(capacity = newMessagesCount) {
                for (activeNotification in activeNotifications) {
                    add(activeNotification.content.messageReference)
                }
                for (inactiveNotification in inactiveNotifications) {
                    add(inactiveNotification.content.messageReference)
                }
            }
        }

    val activeMessageReferences: List<MessageReference>
        get() = activeNotifications.map { it.content.messageReference }

    fun isEmpty() = activeNotifications.isEmpty()

    companion object {
        fun create(account: LegacyAccount): NotificationData {
            return NotificationData(
                account = account,
                activeNotifications = emptyList(),
                inactiveNotifications = emptyList(),
                lockScreenNotificationVisibility = LockScreenNotificationVisibility.MESSAGE_COUNT,
            )
        }
    }
}
