package app.smallthings.email.legacy.activity

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.common.activity.ActivityProvider
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mcp.api.McpAppNavigation
import app.smallthings.email.feature.mcp.api.McpAppNavigationException
import app.smallthings.email.feature.mcp.api.McpPreparedNavigation
import app.smallthings.email.feature.mcp.api.McpReaderFormat
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.legacy.activity.compose.MessageActions
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.ui.managefolders.ManageFoldersActivity
import app.smallthings.email.legacy.ui.messageview.MessageViewFragment
import app.smallthings.email.legacy.ui.settings.SettingsActivity
import app.smallthings.email.legacy.ui.settings.account.AccountSettingsActivity
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class LegacyMcpAppNavigation(
    private val application: Context,
    private val activities: ActivityProvider,
    private val accounts: LegacyAccountManager,
    private val stores: MessageStoreManager,
    private val controller: MessagingController,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) : McpAppNavigation {
    override suspend fun prepare(
        screen: String,
        accountId: String?,
        folderId: Long?,
        messageId: Long?,
    ): McpPreparedNavigation {
        val target = withContext(ioDispatcher) { resolveTarget(screen, accountId, folderId, messageId) }
        return object : McpPreparedNavigation {
            override val revision = target.revision

            override suspend fun launch(commit: (() -> String) -> String): String {
                val intent = withContext(ioDispatcher) {
                    try {
                        val current = resolveTarget(screen, accountId, folderId, messageId)
                        if (current.revision != revision) fail("navigation_target_changed")
                        current.intent(application)
                    } catch (failure: McpAppNavigationException) {
                        throw failure
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (_: Exception) {
                        // No Android request can have run during destination resolution.
                        fail("navigation_unavailable")
                    }
                }
                return withContext(mainDispatcher) { dispatch(intent, commit) }
            }
        }
    }

    override suspend fun prepareReaderFormat(
        accountId: String,
        folderId: Long,
        messageId: Long,
        format: McpReaderFormat,
    ): McpPreparedNavigation {
        val target = withContext(ioDispatcher) { resolveTarget(Destination.MESSAGE.wireName, accountId, folderId, messageId) }
        val reference = checkNotNull(target.reference)
        val messagePartId = checkNotNull(target.messagePartId)
        val ownerRevision = withContext(mainDispatcher) {
            currentReader().mcpReaderFormatRevision(reference, messageId, messagePartId) ?: fail("reader_target_changed")
        }
        return object : McpPreparedNavigation {
            override val revision = revisionOf(target.revision, ownerRevision)

            override suspend fun launch(commit: (() -> String) -> String): String {
                withContext(ioDispatcher) {
                    val current = resolveTarget(Destination.MESSAGE.wireName, accountId, folderId, messageId)
                    if (current.revision != target.revision) fail("navigation_target_changed")
                }
                return withContext(mainDispatcher) {
                    commit {
                        currentReader().applyMcpReaderFormat(reference, messageId, messagePartId, ownerRevision, format)
                    }
                }
            }
        }
    }

    private fun currentReader(): MessageViewFragment =
        (activities.getCurrent() as? MessageHomeActivity)?.readerForMcpFormat() ?: fail("reader_not_active")

    private fun resolveTarget(
        screen: String,
        accountId: String?,
        folderId: Long?,
        messageId: Long?,
    ): Target {
        val destination = Destination.entries.firstOrNull { it.wireName == screen }
            ?: fail("invalid_navigation_target")
        if (destination.needsAccount != (accountId != null) ||
            destination.needsFolder != (folderId != null) ||
            destination.needsMessage != (messageId != null) ||
            folderId?.let { it <= 0 } == true || messageId?.let { it <= 0 } == true
        ) fail("invalid_navigation_target")

        if (accountId == null) return Target(destination, revision = revisionOf(screen))
        val account = accounts.findAll().firstOrNull { it.id.toString() == accountId && it.isFinishedSetup }
            ?: fail("account_unavailable")
        val draftsFolderId = account.draftsFolderId.takeIf {
            destination == Destination.DRAFT || destination == Destination.MESSAGE
        }
        val accountRevision = revisionOf(screen, accountId, account.accountNumber, draftsFolderId)
        if (folderId == null) return Target(destination, accountRevision, account.id)
        val store = stores.getMessageStore(account.id)
        val folderRevision = store.getFolder(folderId) {
            revisionOf(accountRevision, it.id, it.serverId, it.type.name, it.isLocalOnly)
        } ?: fail("folder_unavailable")
        if (destination == Destination.FOLDER_SETTINGS) {
            val settings = store.folderSettingSnapshot(folderId) ?: fail("folder_unavailable")
            return Target(destination, revisionOf(folderRevision, settings.revision), account.id, folderId)
        }
        if (messageId == null) return Target(destination, folderRevision, account.id, folderId)
        if (destination == Destination.DRAFT && draftsFolderId != folderId) fail("draft_not_found")
        val uid = store.getMessages(
            "messages.id = ? AND messages.folder_id = ?",
            arrayOf(messageId.toString(), folderId.toString()),
            "messages.id LIMIT 2",
        ) { it.messageServerId }.singleOrNull() ?: fail("message_not_found")
        val message = try {
            controller.loadMessageMetadata(account.id, folderId, uid)
        } catch (_: IllegalArgumentException) {
            fail("message_not_found")
        } catch (_: MessagingException) {
            fail("message_not_found")
        }
        if (message.databaseId != messageId || message.isSet(Flag.DELETED)) fail("message_not_found")
        val messagePartId = message.messagePartId
        val messageRevision = revisionOf(folderRevision, messageId, uid, messagePartId, message.messageId)
        return Target(destination, messageRevision, account.id, folderId, MessageReference(account.id, folderId, uid), messagePartId)
    }

    private fun dispatch(intent: Intent, commit: (() -> String) -> String): String {
        val activity = activities.getCurrent()?.takeUnless { it.isFinishing || it.isDestroyed }
        // The provider service does not negotiate a caller's background launch privileges.
        val context = activity ?: if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            application
        } else {
            fail("foreground_required")
        }
        return commit { startActivity(context, intent) }
    }

    private fun startActivity(context: Context, intent: Intent): String {
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            fail("navigation_unavailable")
        } catch (_: SecurityException) {
            fail("navigation_unavailable")
        }
        return "launch_requested"
    }

    private data class Target(
        val destination: Destination,
        val revision: String,
        val accountId: AccountId? = null,
        val folderId: Long? = null,
        val reference: MessageReference? = null,
        val messagePartId: Long? = null,
    ) {
        fun intent(context: Context): Intent = when (destination) {
            Destination.HOME -> MessageHomeActivity.intentDisplaySearch(
                context, search = null, noThreading = false, newTask = false, clearTop = true,
            )
            Destination.SETTINGS -> SettingsActivity.getIntent(context)
            Destination.ACCOUNT_SETTINGS ->
                AccountSettingsActivity.getIntent(context, requireNotNull(accountId).toString())
            Destination.FOLDER_SETTINGS -> ManageFoldersActivity.folderSettingsIntent(context, requireNotNull(accountId), requireNotNull(folderId))
            Destination.FOLDER -> {
                val search = LocalMessageSearch().apply {
                    addAccountId(requireNotNull(accountId))
                    addAllowedFolder(requireNotNull(folderId))
                }
                MessageHomeActivity.intentDisplaySearch(
                    context, search, noThreading = false, newTask = false, clearTop = true,
                )
            }
            Destination.MESSAGE -> MessageHomeActivity.actionDisplayMessageIntent(context, requireNotNull(reference))
            Destination.REPLY, Destination.REPLY_ALL -> MessageActions.getActionReplyIntent(
                context, requireNotNull(reference), replyAll = destination == Destination.REPLY_ALL,
                decryptionResult = null,
            )
            Destination.DRAFT -> MessageActions.getActionEditDraftIntent(context, requireNotNull(reference))
        }
    }

    private enum class Destination(
        val wireName: String,
        val needsAccount: Boolean = false,
        val needsFolder: Boolean = false,
        val needsMessage: Boolean = false,
    ) {
        HOME("home"),
        SETTINGS("settings"),
        ACCOUNT_SETTINGS("account_settings", needsAccount = true),
        FOLDER_SETTINGS("folder_settings", needsAccount = true, needsFolder = true),
        FOLDER("folder", needsAccount = true, needsFolder = true),
        MESSAGE("message", needsAccount = true, needsFolder = true, needsMessage = true),
        REPLY("reply", needsAccount = true, needsFolder = true, needsMessage = true),
        REPLY_ALL("reply_all", needsAccount = true, needsFolder = true, needsMessage = true),
        DRAFT("draft", needsAccount = true, needsFolder = true, needsMessage = true),
    }

    private fun revisionOf(vararg values: Any?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (value in values) {
            val bytes = value?.toString()?.encodeToByteArray()
            digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes?.size ?: -1).array())
            if (bytes != null) digest.update(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun fail(code: String): Nothing = throw McpAppNavigationException(code)
}
