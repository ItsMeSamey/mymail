package app.smallthings.email.legacy.notification

import android.app.PendingIntent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationCompat.WearableExtender
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.notification.NotificationAction.*

internal data class NotificationActionPlan(
    val phone: List<NotificationAction>,
    val wear: List<NotificationAction>,
) {
    init {
        check(phone.size <= 3 && Star !in wear)
    }

    fun validateSummary() {
        check(phone.all { it == MarkAsRead || it == Delete })
        check(wear.all { it == MarkAsRead || it == Delete || it == Archive })
    }

    companion object {
        fun single(
            order: List<String>,
            cutoff: Int,
            hasArchive: Boolean,
            hasSpam: Boolean,
            phoneDelete: Boolean,
            confirmDelete: Boolean,
            confirmSpam: Boolean,
        ): NotificationActionPlan {
            val spam = hasSpam && !confirmSpam
            // Hidden actions consume their configured slots. Never backfill past the cutoff.
            val phone = NotificationAction.settingsOrder(order).take(cutoff.coerceIn(0, 3)).filter {
                when (it) {
                    Delete -> phoneDelete
                    Archive -> hasArchive
                    Spam -> spam
                    Reply, MarkAsRead, Star -> true
                }
            }
            return NotificationActionPlan(phone, wearable(hasArchive, confirmDelete, single = true, spam = spam))
        }

        fun summary(hasArchive: Boolean, confirmDelete: Boolean) = NotificationActionPlan(
            phone = listOf(MarkAsRead, Delete),
            wear = wearable(hasArchive, confirmDelete, single = false, spam = false),
        )

        private fun wearable(hasArchive: Boolean, confirmDelete: Boolean, single: Boolean, spam: Boolean) =
            buildList {
                if (single) add(Reply)
                add(MarkAsRead)
                if (!confirmDelete) add(Delete)
                if (hasArchive) add(Archive)
                if (spam) add(Spam)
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
        Reply -> creator.createReplyPendingIntent(message)
        MarkAsRead -> creator.createMarkMessageAsReadPendingIntent(message)
        Delete -> creator.createDeleteMessagePendingIntent(message)
        Archive -> creator.createArchiveMessagePendingIntent(message)
        Spam -> creator.createMarkMessageAsSpamPendingIntent(message)
        Star -> creator.createMarkMessageAsStarPendingIntent(message)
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
        MarkAsRead -> creator.createMarkAllAsReadPendingIntent(accountId, messages)
        Delete -> creator.createDeleteAllPendingIntent(accountId, messages)
        Archive -> creator.createArchiveAllPendingIntent(accountId, messages)
        else -> error("Unsupported summary action")
    }
}

private inline fun NotificationCompat.Builder.bindActions(
    plan: NotificationActionPlan,
    resources: NotificationResourceProvider,
    summary: Boolean,
    intent: (NotificationAction) -> PendingIntent,
) = apply {
    plan.phone.forEach { action ->
        addAction(resources.icon(action, false), resources.title(action, false), intent(action))
    }
    val wear = WearableExtender()
    plan.wear.forEach { action ->
        val icon = resources.icon(action, true)
        val title = resources.title(action, summary)
        wear.addAction(NotificationCompat.Action.Builder(icon, title, intent(action)).build())
    }
    extend(wear)
}

private fun NotificationResourceProvider.icon(action: NotificationAction, wear: Boolean) = when (action) {
    Reply -> if (wear) wearIconReplyAll else iconReply
    MarkAsRead -> if (wear) wearIconMarkAsRead else iconMarkAsRead
    Delete -> if (wear) wearIconDelete else iconDelete
    Archive -> if (wear) wearIconArchive else iconArchive
    Spam -> if (wear) wearIconMarkAsSpam else iconMarkAsSpam
    Star -> iconStar
}

// Phone summaries deliberately use the singular labels. Only Wear summaries use "all".
private fun NotificationResourceProvider.title(action: NotificationAction, plural: Boolean) = when (action) {
    Reply -> actionReply()
    MarkAsRead -> if (plural) actionMarkAllAsRead() else actionMarkAsRead()
    Delete -> if (plural) actionDeleteAll() else actionDelete()
    Archive -> if (plural) actionArchiveAll() else actionArchive()
    Spam -> actionMarkAsSpam()
    Star -> actionStar()
}
