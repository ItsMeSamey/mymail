package app.smallthings.email.legacy.controller

import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.feature.search.sql.StoreSql
import app.smallthings.email.compat.legacy.mailstore.SaveMessageData
import app.smallthings.email.legacy.backend.api.Backend
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingAppend
import app.smallthings.email.legacy.controller.MessagingControllerCommands.PendingReplace
import app.smallthings.email.legacy.mail.FetchProfile
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.mailstore.SaveMessageDataCreator
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.feature.mail.message.list.LocalMessageUidPrefixProvider
import org.jetbrains.annotations.NotNull

private const val TAG = "DraftOperations"
private const val NO_PREDECESSOR_ID = 0L

internal class DraftOperations(
    private val messagingController: @NotNull MessagingController,
    private val messageStoreManager: @NotNull MessageStoreManager,
    private val saveMessageDataCreator: SaveMessageDataCreator,
    private val localMessageUidPrefixProvider: LocalMessageUidPrefixProvider,
    private val accountManager: LegacyAccountManager,
) {

    fun saveDraft(
        accountId: AccountId,
        message: Message,
        existingDraftId: Long?,
        plaintextSubject: String?,
    ): Long? {
        val account = accountManager.findById(accountId) ?: return null
        return try {
            val draftsFolderId = account.draftsFolderId ?: error("No Drafts folder configured")

            val messageId = if (messagingController.supportsUpload(accountId)) {
                messagingController.runLocalMessageTransaction(accountId) {
                    saveDraftInTransaction(accountId, message, draftsFolderId, existingDraftId, plaintextSubject)
                }
            } else {
                saveDraftLocally(accountId, message, draftsFolderId, existingDraftId, plaintextSubject)
            }

            messageId
        } catch (e: MessagingException) {
            Log.e(TAG, e, "Unable to save message as draft.")
            null
        }
    }

    private fun saveDraftInTransaction(
        accountId: AccountId,
        message: Message,
        folderId: Long,
        existingDraftId: Long?,
        subject: String?,
    ): Long {
        val localFolder = messagingController.getLocalStoreOrThrow(accountId).getFolder(folderId)
        localFolder.open()
        if (localFolder.isLocalOnly) {
            return saveDraftLocally(accountId, message, folderId, existingDraftId, subject)
        }

        val messageStore = messageStoreManager.getMessageStore(accountId)
        val messageId = messageStore.saveLocalMessage(folderId, message.toSaveMessageData(subject))
        val previousDraftMessage = existingDraftId?.let(localFolder::getMessage)

        previousDraftMessage?.markDraftSuperseded()
        val deleteMessageId = previousDraftMessage?.databaseId ?: NO_PREDECESSOR_ID
        val uploadLocalUid = messageStore.getMessageServerId(messageId)
            ?: throw MessagingException("New draft revision has no local UID")
        val replace = PendingReplace.create(
            folderId, messageId, deleteMessageId, uploadLocalUid, message.messageId.requireDraftIdentity(),
            previousDraftMessage?.messageId,
        )
        messagingController.queuePendingCommand(accountId, replace)

        messagingController.processPendingCommands(accountId)

        return messageId
    }

    private fun saveDraftLocally(
        accountId: AccountId,
        message: Message,
        folderId: Long,
        existingDraftId: Long?,
        plaintextSubject: String?,
    ): Long {
        val messageStore = messageStoreManager.getMessageStore(accountId)
        val messageData = message.toSaveMessageData(plaintextSubject)

        return messageStore.saveLocalMessage(folderId, messageData, existingDraftId)
    }

    private enum class Step {
        Stop, FindSuccessor, Retire, Missing, Stale, Probe, Verify, Adopt,
        Unconfirmed, TransferCleanup, MissingBody, Upload,
    }

    // Query live rows again inside the cleanup transaction, not a stale replay snapshot.
    // Only the chosen row needs a JVM command object; non-replacement records stay in SQLite.
    private fun LocalStore.successor(
        after: Long, folder: Long, revision: Long, unique: Boolean = true,
        identity: String? = null, predecessor: Long = 0, predecessorIdentity: String? = null,
    ): PendingReplace? = database.execute(false) { db ->
        val kind = MessagingControllerCommands.COMMAND_REPLACE
        db.rawQuery(StoreSql.SUCCESSORS.sql,
            arrayOf(after.toString(), kind)).use { cursor ->
            var match: PendingReplace? = null
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val payload = PendingCommandSerializer.draftSuccessorV1(id, cursor.getString(1), folder, revision,
                    identity, predecessor, predecessorIdentity) ?: continue
                if (match != null) throw MessagingException("Pending draft successor is ambiguous")
                match = PendingCommandSerializer.getInstance().unserialize(id, kind, payload) as PendingReplace
                if (!unique) break
            }
            match
        }
    }

    // True means the durable queue changed and its in-memory snapshot must be reloaded.
    fun processPendingReplace(command: PendingReplace, accountId: AccountId): Boolean {
        val localStore = messagingController.getLocalStoreOrThrow(accountId)
        val localFolder = localStore.getFolder(command.folderId)
        localFolder.open()
        // Older versions could queue a replacement for a local-only Drafts folder.
        if (localFolder.isLocalOnly) return false

        val current = localFolder.getMessage(command.uploadMessageId)
        fun inspect(successor: Int) = Step.entries[PendingCommandSerializer.draftInspectV1(
            current != null, current?.isSet(Flag.DELETED) == true, (current?.messagePartId ?: 0L) > 0,
            successor, command.uploadMessageIdentity == null || current?.messageId == command.uploadMessageIdentity,
            current?.uid?.isLocalUid() == true, command.uploadLocalUid == null || current?.uid == command.uploadLocalUid,
        )]
        var step = inspect(-1)
        if (step == Step.FindSuccessor) {
            val next = localStore.successor(command.databaseId, command.folderId, command.uploadMessageId, unique = false)
            step = inspect(if (next == null) 0 else 1)
        }
        when (step) {
            Step.Retire -> return false
            Step.Missing -> throw MessagingException("Pending draft revision is unavailable")
            Step.Stale -> throw staleDraftRevision()
            Step.Probe, Step.Verify -> Unit
            else -> throw MessagingException("Invalid draft replay decision")
        }
        checkNotNull(current)
        val previous = command.deleteMessageId.takeIf { it > NO_PREDECESSOR_ID }
            ?.let(localFolder::getMessage)?.takeIf { message ->
                val expected = command.deleteMessageIdentity
                if (expected != null) message.messageId == expected else command.uploadMessageIdentity == null
            }
        val backend = messagingController.getBackend(accountId)

        val replacementUid = if (step == Step.Probe) {
            val revisionId = current.messageId.requireDraftIdentity()
            if (revisionId == previous?.messageId) throw MessagingException("Draft revisions share an identity")

            val remoteUid = backend.findDraftByMessageId(localFolder.serverId, revisionId)
            val latest = localFolder.getMessage(command.uploadMessageId) ?: throw staleDraftRevision()
            val oldUid = latest.uid
            val decision = Step.entries[PendingCommandSerializer.draftProbeV1(
                oldUid == current.uid && latest.messageId == revisionId, remoteUid != null,
                latest.isSet(Flag.X_REMOTE_COPY_STARTED), latest.isSet(Flag.DELETED), latest.messagePartId > 0,
            )]
            val confirmedUid = when (decision) {
                Step.Stale -> throw staleDraftRevision()
                Step.Adopt -> checkNotNull(remoteUid)
                Step.Unconfirmed -> throw MessagingException("Acknowledged draft upload is still unconfirmed")
                Step.MissingBody -> throw MessagingException("Pending draft body is unavailable")
                Step.Upload -> uploadMessage(backend, accountId, localFolder, latest, oldUid, revisionId)
                Step.TransferCleanup -> {
                    transferCleanup(localStore, localFolder, command, latest, previous?.messageId)
                    try {
                        destroyPlaceholderIfCurrent(accountId, localFolder, latest)
                    } catch (cancelled: java.util.concurrent.CancellationException) {
                        throw cancelled
                    } catch (interrupted: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw interrupted
                    } catch (_: Exception) {
                        Log.w(TAG, "Could not remove superseded local draft placeholder")
                    }
                    return true
                }
                else -> throw MessagingException("Invalid draft probe decision")
            }
            bindRemoteUid(accountId, localFolder, latest, oldUid, confirmedUid, previous?.uid)
            confirmedUid
        } else {
            if (previous != null) {
                val identity = current.messageId.requireDraftIdentity()
                if (identity == previous.messageId ||
                    backend.confirmDraftUpload(localFolder.serverId, identity, current.uid) != current.uid
                ) {
                    throw MessagingException("Replacement draft is no longer confirmed")
                }
            }
            current.uid
        }

        if (previous != null) deletePreviousMessage(backend, accountId, localFolder, previous, replacementUid)
        return false
    }

    // Before PendingReplace, draft creation used the same Append command as sent copies.
    // Identify draft placeholders by the durable same-folder replacement dependency.
    fun reconcileSupersededAppend(
        localStore: LocalStore,
        localFolder: LocalFolder,
        localMessage: LocalMessage,
        accountId: AccountId,
        append: PendingAppend,
    ): Boolean {
        if (!localMessage.isSet(Flag.DELETED)) return false
        localStore.successor(append.databaseId, append.folderId, localMessage.databaseId) ?: return false

        val identity = localMessage.messageId.requireDraftIdentity()
        val remoteUid = messagingController.getBackend(accountId).findDraftByMessageId(localFolder.serverId, identity)
        if (remoteUid != null) {
            bindRemoteUid(accountId, localFolder, localMessage, localMessage.uid, remoteUid, previousUid = null)
        }
        return true
    }

    private fun transferCleanup(
        localStore: LocalStore,
        localFolder: LocalFolder,
        command: PendingReplace,
        expected: LocalMessage,
        previousIdentity: String?,
    ) {
        localStore.database.execute(true) {
            val current = localFolder.getMessage(command.uploadMessageId)
            if (current == null || current.uid != expected.uid || current.messageId != expected.messageId) {
                throw staleDraftRevision()
            }
            if (!current.isSet(Flag.DELETED)) {
                throw MessagingException("Superseded draft changed before cleanup transfer")
            }
            val next = localStore.successor(command.databaseId, command.folderId, command.uploadMessageId,
                identity = checkNotNull(expected.messageId), predecessor = command.deleteMessageId,
                predecessorIdentity = command.deleteMessageIdentity ?: previousIdentity)
                ?: throw MessagingException("Pending draft successor is unavailable or ambiguous")

            localStore.replacePendingCommand(next, next)
            localStore.removePendingCommand(command)
        }
    }

    private fun uploadMessage(
        backend: Backend,
        accountId: AccountId,
        localFolder: LocalFolder,
        localMessage: LocalMessage,
        oldUid: String,
        revisionId: String,
    ): String {
        val folderServerId = localFolder.serverId
        if (localMessage.messagePartId <= 0) throw MessagingException("Pending draft body is unavailable")
        val fetchProfile = FetchProfile().apply {
            add(FetchProfile.Item.BODY)
        }
        localFolder.fetch(listOf(localMessage), fetchProfile, null)

        val reportedUid = backend.uploadMessage(folderServerId, localMessage)
        // PendingReplace uses this local flag for an acknowledged append with a UID still to confirm.
        // Legacy PendingAppend continues to use it for any started attempt.
        messagingController.runLocalMessageTransaction(accountId) {
            val saved = localFolder.getMessage(localMessage.databaseId)
            if (saved == null || saved.uid != oldUid || saved.messageId != revisionId) {
                throw staleDraftRevision()
            }
            saved.setFlag(Flag.X_REMOTE_COPY_STARTED, true)
        }
        return backend.confirmDraftUpload(folderServerId, revisionId, reportedUid)
            ?: throw MessagingException("Uploaded draft identity could not be confirmed")
    }

    private fun bindRemoteUid(
        accountId: AccountId,
        localFolder: LocalFolder,
        localMessage: LocalMessage,
        oldUid: String,
        remoteUid: String,
        previousUid: String?,
    ) {
        if (remoteUid.isBlank() || remoteUid.isLocalUid() || remoteUid == previousUid) {
            throw MessagingException("Invalid UID for pending draft revision")
        }
        messagingController.runLocalMessageTransaction(accountId) {
            val saved = localFolder.getMessage(localMessage.databaseId)
            if (saved == null || saved.uid != oldUid || saved.messageId != localMessage.messageId) {
                throw staleDraftRevision()
            }
            val existing = localFolder.getMessage(remoteUid)
            if (existing != null && existing.databaseId != localMessage.databaseId) {
                throw MessagingException("Confirmed draft UID is already present in the local folder")
            }
            localMessage.uid = remoteUid
            localFolder.changeUid(localMessage)
        }
        for (listener in messagingController.listeners) {
            try {
                listener.messageUidChanged(accountId, localFolder.databaseId, oldUid, remoteUid)
            } catch (_: Exception) {
                Log.w(TAG, "A draft UID change listener failed")
            }
        }
    }

    private fun deletePreviousMessage(
        backend: Backend,
        accountId: AccountId,
        localFolder: LocalFolder,
        previous: LocalMessage,
        currentUid: String,
    ) {
        if (!previous.isSet(Flag.DELETED)) throw MessagingException("Previous draft is no longer a placeholder")
        if (previous.uid == currentUid) throw MessagingException("Draft revisions share a UID")
        if (!previous.uid.isLocalUid()) {
            val expectedIdentity = previous.messageId.requireDraftIdentity()
            backend.deleteDraftIfIdentityMatches(localFolder.serverId, expectedIdentity, previous.uid)
        }

        destroyPlaceholderIfCurrent(accountId, localFolder, previous)
    }

    private fun destroyPlaceholderIfCurrent(accountId: AccountId, localFolder: LocalFolder, expected: LocalMessage) {
        messagingController.runLocalMessageTransaction(accountId) {
            val current = localFolder.getMessage(expected.databaseId)
            if (current != null && current.isSet(Flag.DELETED) &&
                current.uid == expected.uid && current.messageId == expected.messageId
            ) {
                current.destroy()
            }
        }
    }

    private fun staleDraftRevision() = MessagingException("Pending draft revision was replaced", true)

    private fun String.isLocalUid(): Boolean = startsWith(localMessageUidPrefixProvider.get())

    private fun String?.requireDraftIdentity(): String {
        return this?.takeIf {
            it.length > 2 && it.first() == '<' && it.last() == '>' && it.none(Char::isWhitespace)
        } ?: throw MessagingException("Pending draft identity is unavailable")
    }

    private fun Message.toSaveMessageData(subject: String?): SaveMessageData {
        return saveMessageDataCreator.createSaveMessageData(this, MessageDownloadState.FULL, subject)
    }
}
