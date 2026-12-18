package app.smallthings.email.legacy.notification

import android.app.PendingIntent
import android.app.PendingIntent.FLAG_CANCEL_CURRENT
import android.app.PendingIntent.FLAG_UPDATE_CURRENT
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.PendingIntentCompat
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.feature.launcher.FeatureLauncherActivity
import app.smallthings.email.compat.feature.launcher.FeatureLauncherTarget
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.legacy.activity.MessageHomeActivity
import app.smallthings.email.legacy.activity.compose.MessageActions
import app.smallthings.email.legacy.ui.messagelist.DefaultFolderProvider
import app.smallthings.email.legacy.ui.notification.DeleteConfirmationActivity
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.search.legacy.LocalMessageSearch

/**
 * This class contains methods to create the [PendingIntent]s for the actions of our notifications.
 *
 * **Note:**
 * We need to take special care to ensure the `PendingIntent`s are unique as defined in the documentation of
 * [PendingIntent]. Otherwise selecting a notification action might perform the action on the wrong message.
 *
 * We add unique values to `Intent.data` so we end up with unique `PendingIntent`s.
 *
 * In the past we've used the notification ID as `requestCode` argument when creating a `PendingIntent`. But since we're
 * reusing notification IDs, it's safer to make sure the `Intent` itself is unique.
 */
internal class LegacyMailNotificationActionCreator(
    private val context: Context,
    private val defaultFolderProvider: DefaultFolderProvider,
    private val accountManager: LegacyAccountManager,
    private val generalSettingsManager: GeneralSettingsManager,
) : NotificationActionCreator {
    private val confirmDelete get() = generalSettingsManager.getConfig().interaction.isConfirmDeleteFromNotification

    override fun createViewMessagePendingIntent(messageReference: MessageReference): PendingIntent {
        val unified = isInInbox(messageReference.accountId, listOf(messageReference.folderId))
        return single(if (unified) ActionRow.MessageUnified else ActionRow.Message, messageReference)
    }

    override fun createViewFolderPendingIntent(accountId: AccountId, folderId: Long) =
        view(ActionRow.Folder, accountId, folderId)

    override fun createViewMessagesPendingIntent(accountId: AccountId, messageReferences: List<MessageReference>): PendingIntent {
        val folderIds = messageReferences.asSequence().map { it.folderId }.toSet()
        return when {
            isInInbox(accountId, folderIds) -> view(ActionRow.UnifiedInbox, accountId)
            folderIds.size == 1 -> view(ActionRow.Folder, accountId, folderIds.first())
            else -> view(ActionRow.NewMessages, accountId)
        }
    }

    override fun createViewFolderListPendingIntent(accountId: AccountId) =
        view(ActionRow.Folder, accountId, defaultFolderProvider.getDefaultFolder(accountId))

    override fun createDismissAllMessagesPendingIntent(accountId: AccountId) = batch(ActionRow.DismissAll, accountId)
    override fun createDismissMessagePendingIntent(messageReference: MessageReference) = single(ActionRow.Dismiss, messageReference)
    override fun createReplyPendingIntent(messageReference: MessageReference) = single(ActionRow.Reply, messageReference)
    override fun createMarkMessageAsReadPendingIntent(messageReference: MessageReference) = single(ActionRow.Read, messageReference)
    override fun createArchiveMessagePendingIntent(messageReference: MessageReference) = single(ActionRow.Archive, messageReference)
    override fun createMarkMessageAsSpamPendingIntent(messageReference: MessageReference) = single(ActionRow.Spam, messageReference)
    override fun createMarkMessageAsStarPendingIntent(messageReference: MessageReference) = single(ActionRow.Star, messageReference)

    override fun createDeleteMessagePendingIntent(messageReference: MessageReference) =
        single(if (confirmDelete) ActionRow.ConfirmDelete else ActionRow.Delete, messageReference)

    override fun createMarkAllAsReadPendingIntent(accountId: AccountId, messageReferences: List<MessageReference>) =
        batch(ActionRow.ReadAll, accountId, messageReferences)

    override fun createArchiveAllPendingIntent(accountId: AccountId, messageReferences: List<MessageReference>) =
        batch(ActionRow.ArchiveAll, accountId, messageReferences)

    override fun createDeleteAllPendingIntent(accountId: AccountId, messageReferences: List<MessageReference>) =
        batch(if (confirmDelete) ActionRow.ConfirmAll else ActionRow.DeleteAll, accountId, messageReferences)

    override fun getEditIncomingServerSettingsIntent(account: LegacyAccount) = edit(ActionRow.Incoming, account)
    override fun getEditOutgoingServerSettingsIntent(account: LegacyAccount) = edit(ActionRow.Outgoing, account)

    private fun single(row: ActionRow, reference: MessageReference): PendingIntent {
        val recipe = AndroidNotificationActions[row]
        val intent = when (recipe.target) {
            Target.Message, Target.MessageUnified ->
                MessageHomeActivity.actionDisplayMessageIntent(context, reference, recipe.target == Target.MessageUnified)
            Target.Reply -> MessageActions.getActionReplyIntent(context, reference)
            Target.ConfirmDelete -> DeleteConfirmationActivity.getIntent(context, reference)
            Target.Dismiss -> NotificationActionIntents.createDismissMessageIntent(context, reference)
            Target.Read -> NotificationActionIntents.createMarkMessageAsReadIntent(context, reference)
            Target.Delete -> NotificationActionIntents.createDeleteMessageIntent(context, reference)
            Target.Archive -> NotificationActionIntents.createArchiveMessageIntent(context, reference)
            Target.Spam -> NotificationActionIntents.createMarkMessageAsSpamIntent(context, reference)
            Target.Star -> NotificationActionIntents.createMarkMessageAsStarIntent(context, reference)
            else -> error("Invalid notification message target")
        }
        return identified(recipe, intent) { append(reference.toIdentityString()) }
    }

    private fun batch(row: ActionRow, accountId: AccountId, references: List<MessageReference> = emptyList()): PendingIntent {
        val recipe = AndroidNotificationActions[row]
        val intent = when (recipe.target) {
            Target.ConfirmDelete -> DeleteConfirmationActivity.getIntent(context, references)
            Target.Dismiss -> NotificationActionIntents.createDismissAllMessagesIntent(context, accountId)
            Target.Read -> NotificationActionIntents.createMarkAllAsReadIntent(context, accountId, references)
            Target.Delete -> NotificationActionIntents.createDeleteAllMessagesIntent(context, accountId, references)
            Target.Archive -> NotificationActionIntents.createArchiveAllIntent(context, accountId, references)
            else -> error("Invalid notification batch target")
        }
        return identified(recipe, intent) {
            if (!recipe.omitsAccount) append(accountId).append('/')
            append(System.currentTimeMillis())
        }
    }

    private fun view(row: ActionRow, accountId: AccountId, folderId: Long = 0): PendingIntent {
        val recipe = AndroidNotificationActions[row]
        return when (recipe.target) {
            Target.Folder -> {
                val search = LocalMessageSearch().apply {
                    addAllowedFolder(folderId)
                    addAccountId(accountId)
                }
                val intent = MessageHomeActivity.intentDisplaySearch(context, search, noThreading = false,
                    newTask = true, clearTop = true)
                identified(recipe, intent) { append(accountId).append('/').append(folderId) }
            }
            Target.UnifiedInbox ->
                identified(recipe, MessageHomeActivity.createUnifiedInboxIntent(context, accountId)) { append(accountId) }
            Target.NewMessages ->
                identified(recipe, MessageHomeActivity.createNewMessagesIntent(context, accountId)) { append(accountId) }
            else -> error("Invalid notification view target")
        }
    }

    private fun edit(row: ActionRow, account: LegacyAccount): PendingIntent {
        val recipe = AndroidNotificationActions[row]
        val target = when (recipe.target) {
            Target.Incoming -> FeatureLauncherTarget.AccountEditIncomingSettings(account.id)
            Target.Outgoing -> FeatureLauncherTarget.AccountEditOutgoingSettings(account.id)
            else -> error("Invalid notification settings target")
        }
        return pending(recipe, FeatureLauncherActivity.getIntent(context = context, target = target), account.accountNumber)
    }

    private inline fun identified(recipe: Recipe, intent: Intent, appendIdentity: StringBuilder.() -> Unit): PendingIntent {
        intent.data = Uri.parse(buildString {
            append("data:,").append(recipe.namespace).append('/')
            appendIdentity()
        })
        return pending(recipe, intent)
    }

    private fun pending(recipe: Recipe, intent: Intent, requestCode: Int = 0): PendingIntent {
        val flags = if (recipe.cancels) FLAG_CANCEL_CURRENT else FLAG_UPDATE_CURRENT
        return if (recipe.service) {
            checkNotNull(PendingIntentCompat.getService(context, requestCode, intent, flags, false)) {
                "Failed to create service PendingIntent"
            }
        } else {
            checkNotNull(PendingIntentCompat.getActivity(context, requestCode, intent, flags, false)) {
                "Failed to create activity PendingIntent"
            }
        }
    }

    private fun isInInbox(accountId: AccountId, folderIds: Collection<Long>): Boolean {
        val inboxFolderId = accountManager.findById(accountId)?.inboxFolderId ?: return false
        return folderIds.all { it == inboxFolderId }
    }
}

// V1 rows and target slots match notification/actions.rs; only platform construction runs per action.
private enum class ActionRow {
    Message, MessageUnified, Folder, UnifiedInbox, NewMessages,
    Dismiss, Reply, Read, Delete, ConfirmDelete, Archive, Spam, Star,
    DismissAll, ReadAll, DeleteAll, ConfirmAll, ArchiveAll, Incoming, Outgoing,
}

private enum class Target {
    Message, MessageUnified, Folder, UnifiedInbox, NewMessages, Reply, ConfirmDelete, Incoming, Outgoing,
    Dismiss, Read, Delete, Archive, Spam, Star,
}

private class Recipe(val target: Target, private val flags: Int, val namespace: String) {
    val service get() = flags and 1 != 0
    val cancels get() = flags and 2 != 0
    val omitsAccount get() = flags and 4 != 0
}

private object AndroidNotificationActions {
    private val recipes by lazy {
        MailNativeLibrary.load()
        layoutV1().lineSequence().filter { it.isNotEmpty() }.map { line ->
            val (target, flags, namespace) = line.split(':', limit = 3)
            Recipe(Target.entries[target.toInt()], flags.toInt(), namespace)
        }.toList().also { check(it.size == ActionRow.entries.size) }
    }

    operator fun get(row: ActionRow): Recipe = recipes[row.ordinal]
    private external fun layoutV1(): String
}
