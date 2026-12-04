package app.smallthings.email.legacy.notification

import app.smallthings.email.core.common.notification.NotificationActionTokens
import org.smallthingz.ui.NativeMailNotification as Native

/** Only scalar settings and counts cross JNI. Android keeps styled text, IDs, and PendingIntents. */
internal object PortableNotificationPresentation {
    fun preferenceOrder(tokens: List<String>): Int {
        var order = 0
        for (token in tokens) {
            val action = when (token) {
                NotificationActionTokens.REPLY -> Native.REPLY
                NotificationActionTokens.MARK_AS_READ -> Native.READ
                NotificationActionTokens.DELETE -> Native.DELETE
                NotificationActionTokens.STAR -> Native.STAR
                NotificationActionTokens.ARCHIVE -> Native.ARCHIVE
                NotificationActionTokens.SPAM -> Native.SPAM
                else -> continue
            }
            order = Native.appendAction(order, action)
            if (order ushr 20 != 0) break
        }
        return order
    }

    fun singleActions(plan: Long): List<NotificationAction> = phoneActions(plan) { action ->
        when (action) {
            Native.REPLY -> NotificationAction.Reply
            Native.READ -> NotificationAction.MarkAsRead
            Native.DELETE -> NotificationAction.Delete
            Native.STAR -> NotificationAction.Star
            Native.ARCHIVE -> NotificationAction.Archive
            Native.SPAM -> NotificationAction.Spam
            else -> error("Unsupported single notification action")
        }
    }

    fun summaryActions(plan: Long): List<SummaryNotificationAction> = phoneActions(plan) { action ->
        when (action) {
            Native.READ -> SummaryNotificationAction.MarkAsRead
            Native.DELETE -> SummaryNotificationAction.Delete
            else -> error("Unsupported summary notification action")
        }
    }

    private inline fun <T> phoneActions(plan: Long, decode: (Int) -> T): List<T> = buildList {
        for (slot in 0 until 3) {
            val action = Native.phoneAction(plan, slot)
            if (action == 0) break
            add(decode(action))
        }
    }

    fun singleWearActions(plan: Long): List<WearNotificationAction> = buildList {
        if (Native.hasWearAction(plan, Native.REPLY)) add(WearNotificationAction.Reply)
        if (Native.hasWearAction(plan, Native.READ)) add(WearNotificationAction.MarkAsRead)
        if (Native.hasWearAction(plan, Native.DELETE)) add(WearNotificationAction.Delete)
        if (Native.hasWearAction(plan, Native.ARCHIVE)) add(WearNotificationAction.Archive)
        if (Native.hasWearAction(plan, Native.SPAM)) add(WearNotificationAction.Spam)
    }

    fun summaryWearActions(plan: Long): List<SummaryWearNotificationAction> = buildList {
        if (Native.hasWearAction(plan, Native.READ)) add(SummaryWearNotificationAction.MarkAsRead)
        if (Native.hasWearAction(plan, Native.DELETE)) add(SummaryWearNotificationAction.Delete)
        if (Native.hasWearAction(plan, Native.ARCHIVE)) add(SummaryWearNotificationAction.Archive)
    }
}
