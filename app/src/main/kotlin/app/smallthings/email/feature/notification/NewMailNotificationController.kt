package app.smallthings.email.legacy.notification

import androidx.core.app.NotificationManagerCompat
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.feature.account.AccountId

/**
 * Handle notifications for new messages.
 */
internal class NewMailNotificationController(
    private val notificationManager: NotificationManagerCompat,
    private val newMailNotificationManager: NewMailNotificationManager,
    private val summaryNotificationCreator: SummaryNotificationCreator,
    private val singleMessageNotificationCreator: SingleMessageNotificationCreator,
) {
    @Synchronized
    fun restoreNewMailNotifications(accounts: List<AccountId>) = NotificationPublication.publish {
        for (account in accounts) {
            val notificationData = newMailNotificationManager.restoreNewMailNotifications(account)

            if (notificationData != null) {
                processNewMailNotificationData(notificationData)
            }
        }
    }

    @Synchronized
    fun addNewMailNotification(accountId: AccountId, message: LocalMessage, silent: Boolean) = NotificationPublication.publish {
        val notificationData = newMailNotificationManager.addNewMailNotification(accountId, message, silent)

        if (notificationData != null) {
            processNewMailNotificationData(notificationData)
        }
    }

    @Synchronized
    fun removeNewMailNotifications(
        accountId: AccountId,
        clearNewMessageState: Boolean,
        selector: (List<MessageReference>) -> List<MessageReference>,
    ) = NotificationPublication.publish {
        val notificationData = newMailNotificationManager.removeNewMailNotifications(
            accountId,
            clearNewMessageState,
            selector,
        )

        if (notificationData != null) {
            processNewMailNotificationData(notificationData)
        }
    }

    @Synchronized
    fun clearNewMailNotifications(accountId: AccountId, clearNewMessageState: Boolean) = NotificationPublication.publish {
        val cancelNotificationIds =
            newMailNotificationManager.clearNewMailNotifications(accountId, clearNewMessageState)

        cancelNotifications(cancelNotificationIds)
    }

    private fun processNewMailNotificationData(notificationData: NewMailNotificationData) {
        cancelNotifications(notificationData.cancelNotificationIds)

        for (singleNotificationData in notificationData.singleNotificationData) {
            createSingleNotification(notificationData.baseNotificationData, singleNotificationData)
        }

        notificationData.summaryNotificationData?.let { summaryNotificationData ->
            createSummaryNotification(notificationData.baseNotificationData, summaryNotificationData)
        }
    }

    private fun cancelNotifications(notificationIds: List<Int>) {
        for (notificationId in notificationIds) {
            notificationManager.cancel(notificationId)
        }
    }

    private fun createSingleNotification(
        baseNotificationData: BaseNotificationData,
        singleNotificationData: SingleNotificationData,
    ) {
        singleMessageNotificationCreator.createSingleNotification(baseNotificationData, singleNotificationData)
    }

    private fun createSummaryNotification(
        baseNotificationData: BaseNotificationData,
        summaryNotificationData: SummaryNotificationData,
    ) {
        summaryNotificationCreator.createSummaryNotification(baseNotificationData, summaryNotificationData)
    }
}

/**
 * LocalStore.notifyChange can synchronously reenter this controller. Finish Android
 * cancellation, singles and summary before publishing the list refresh. Nested
 * commits append to this thread's drain; no account or database handles outlive it.
 */
internal object NotificationPublication {
    private val pending = ThreadLocal<ArrayDeque<() -> Unit>>()

    fun committed(refresh: () -> Unit) {
        val queue = pending.get()
        if (queue == null) refresh() else queue.addLast(refresh)
    }

    fun publish(post: () -> Unit) {
        if (pending.get() != null) return post()
        val queue = ArrayDeque<() -> Unit>()
        pending.set(queue)
        try {
            var failure: Throwable? = null
            fun attempt(action: () -> Unit) {
                try {
                    action()
                } catch (error: Throwable) {
                    if (error is InterruptedException) Thread.currentThread().interrupt()
                    val first = failure
                    if (first == null) failure = error else if (first !== error) first.addSuppressed(error)
                }
            }
            attempt(post)
            while (queue.isNotEmpty()) attempt(queue.removeFirst())
            failure?.let { throw it }
        } finally {
            pending.remove()
        }
    }
}
