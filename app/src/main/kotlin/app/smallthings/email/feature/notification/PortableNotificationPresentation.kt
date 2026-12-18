package app.smallthings.email.legacy.notification

import android.app.PendingIntent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationCompat.WearableExtender
import app.smallthings.email.feature.account.AccountId
import org.smallthingz.ui.NativeMailNotification as Native

/** Only scalar settings and counts cross JNI. Android keeps styled text, IDs, and PendingIntents. */
internal object PortableNotificationPresentation {
    fun preferenceOrder(tokens: List<String>): Int {
        var order = 0
        for (token in tokens) {
            val action = NotificationAction.fromToken(token) ?: continue
            order = Native.appendAction(order, action.nativeId)
            if (order ushr 20 != 0) break
        }
        return order
    }

    // Validate before queuing publication, not after constructing some of the PendingIntents.
    fun validatePhone(plan: Long, summary: Boolean) {
        forEachPhone(plan) {
            if (summary) {
                check(it == Native.READ || it == Native.DELETE) { "Unsupported summary notification action" }
            } else {
                NotificationAction.fromNative(it)
            }
        }
    }

    inline fun forEachPhone(plan: Long, emit: (Int) -> Unit) {
        for (slot in 0 until 3) {
            val action = Native.phoneAction(plan, slot)
            if (action == 0) break
            emit(action)
        }
    }

    inline fun forEachWear(plan: Long, summary: Boolean, emit: (Int) -> Unit) {
        // Native IDs are in Wear display order, with STAR reserved for phones.
        for (action in Native.REPLY..Native.SPAM) {
            when (action) {
                Native.REPLY, Native.SPAM -> if (summary) continue
                Native.READ, Native.DELETE, Native.ARCHIVE -> Unit
                else -> continue
            }
            if (Native.hasWearAction(plan, action)) emit(action)
        }
    }
}

internal fun NotificationCompat.Builder.addMailActions(
    data: SingleNotificationData,
    resources: NotificationResourceProvider,
    creator: NotificationActionCreator,
) = bindActions(data.actionPlan, resources, summary = false) { action ->
    val message = data.content.messageReference
    when (action) {
        Native.REPLY -> creator.createReplyPendingIntent(message)
        Native.READ -> creator.createMarkMessageAsReadPendingIntent(message)
        Native.DELETE -> creator.createDeleteMessagePendingIntent(message)
        Native.ARCHIVE -> creator.createArchiveMessagePendingIntent(message)
        Native.SPAM -> creator.createMarkMessageAsSpamPendingIntent(message)
        Native.STAR -> creator.createMarkMessageAsStarPendingIntent(message)
        else -> error("Unsupported single action")
    }
}

internal fun NotificationCompat.Builder.addMailActions(
    accountId: AccountId,
    data: SummaryInboxNotificationData,
    resources: NotificationResourceProvider,
    creator: NotificationActionCreator,
) = bindActions(data.actionPlan, resources, summary = true) { action ->
    val messages = data.messageReferences
    when (action) {
        Native.READ -> creator.createMarkAllAsReadPendingIntent(accountId, messages)
        Native.DELETE -> creator.createDeleteAllPendingIntent(accountId, messages)
        Native.ARCHIVE -> creator.createArchiveAllPendingIntent(accountId, messages)
        else -> error("Unsupported summary action")
    }
}

private inline fun NotificationCompat.Builder.bindActions(
    plan: Long,
    resources: NotificationResourceProvider,
    summary: Boolean,
    intent: (Int) -> PendingIntent,
) = apply {
    PortableNotificationPresentation.forEachPhone(plan) { action ->
        addAction(resources.icon(action, false), resources.title(action, false), intent(action))
    }
    val wear = WearableExtender()
    PortableNotificationPresentation.forEachWear(plan, summary) { action ->
        val icon = resources.icon(action, true)
        val title = resources.title(action, summary)
        wear.addAction(NotificationCompat.Action.Builder(icon, title, intent(action)).build())
    }
    extend(wear)
}

private fun NotificationResourceProvider.icon(action: Int, wear: Boolean) = when (action) {
    Native.REPLY -> if (wear) wearIconReplyAll else iconReply
    Native.READ -> if (wear) wearIconMarkAsRead else iconMarkAsRead
    Native.DELETE -> if (wear) wearIconDelete else iconDelete
    Native.ARCHIVE -> if (wear) wearIconArchive else iconArchive
    Native.SPAM -> if (wear) wearIconMarkAsSpam else iconMarkAsSpam
    Native.STAR -> iconStar
    else -> error("Unsupported icon")
}

// Phone summaries deliberately use the singular labels. Only Wear summaries use "all".
private fun NotificationResourceProvider.title(action: Int, plural: Boolean) = when (action) {
    Native.REPLY -> actionReply()
    Native.READ -> if (plural) actionMarkAllAsRead() else actionMarkAsRead()
    Native.DELETE -> if (plural) actionDeleteAll() else actionDelete()
    Native.ARCHIVE -> if (plural) actionArchiveAll() else actionArchive()
    Native.SPAM -> actionMarkAsSpam()
    Native.STAR -> actionStar()
    else -> error("Unsupported title")
}
