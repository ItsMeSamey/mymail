package app.smallthings.email.legacy.backend.imap

import app.smallthings.email.legacy.backend.api.ImapTransferJournal
import app.smallthings.email.legacy.mail.store.imap.ImapFolder
import app.smallthings.email.legacy.mail.store.imap.ImapStore
import app.smallthings.email.legacy.mail.store.imap.OpenMode
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.backend.api.PendingMailboxChanged
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.core.common.mail.Flag

private const val TAG = "CommandMoveOrCopyMessages"

internal class CommandMoveOrCopyMessages(private val imapStore: ImapStore) {

    fun moveMessages(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String>? {
        return moveOrCopyMessages(
            srcFolder = sourceFolderServerId,
            destFolder = targetFolderServerId,
            uids = messageServerIds,
            isCopy = false,
        )
    }

    fun copyMessages(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String>? {
        return moveOrCopyMessages(
            srcFolder = sourceFolderServerId,
            destFolder = targetFolderServerId,
            uids = messageServerIds,
            isCopy = true,
        )
    }

    internal fun moveOrCopyMessages(
        srcFolder: String,
        destFolder: String,
        uids: Collection<String>,
        isCopy: Boolean,
        uidValidity: Long? = null,
        markRead: Boolean = false,
        journal: ImapTransferJournal? = null,
    ): Map<String, String>? {
        var remoteSrcFolder: ImapFolder? = null
        var remoteDestFolder: ImapFolder? = null

        return try {
            remoteSrcFolder = imapStore.getFolder(srcFolder)

            if (uids.isEmpty()) {
                Log.i(TAG, "moveOrCopyMessages: no remote messages to move, skipping")
                return null
            }

            remoteSrcFolder.open(OpenMode.READ_WRITE)
            remoteSrcFolder.checkReplayUidValidity(uidValidity)

            val messages = uids.map { uid -> remoteSrcFolder.getMessage(uid) }

            Log.d(
                TAG,
                "moveOrCopyMessages: %d messages, isCopy = %s",
                messages.size,
                isCopy,
            )

            remoteDestFolder = imapStore.getFolder(destFolder)
            if (markRead || journal != null) {
                // Without UIDPLUS a successful transfer can have no destination UIDs. COPY preserves source flags.
                val expectsUidMap = remoteSrcFolder.supportsUidPlus
                if (markRead && !expectsUidMap) remoteSrcFolder.setFlags(messages, setOf(Flag.SEEN), true)
                journal?.submitting()
                val receipt = if (isCopy) remoteSrcFolder.copyWithReceipt(messages, remoteDestFolder)
                    else remoteSrcFolder.moveWithReceipt(messages, remoteDestFolder)
                val expected = uids.toSet()
                val mapping = receipt?.uidMapping.orEmpty().takeIf { values ->
                    values.size <= expected.size && expected.mapNotNull(::positiveUid).toSet().size == expected.size &&
                        expected.containsAll(values.keys) &&
                        values.values.mapNotNull(::positiveUid).toSet().size == values.size
                }.orEmpty()
                if (receipt == null && markRead && expectsUidMap) {
                    // Tagged OK confirms the transfer. Without destination UIDs
                    // the outstanding flag cannot be applied or safely retried.
                    journal?.acknowledgedWithoutFlagTarget()
                    throw PendingMailboxChanged()
                }
                journal?.acknowledged(receipt?.uidValidity?.takeIf { it > 0 }, mapping, receipt == null)
                if (receipt == null) return null
                if (receipt.uidValidity <= 0 || mapping.keys != expected) throw PendingMailboxChanged()
                if (!markRead) return receipt.uidMapping
                remoteDestFolder.open(OpenMode.READ_WRITE)
                // COPYUID binds the new destination UIDs to this specific destination mailbox.
                remoteDestFolder.checkReplayUidValidity(receipt.uidValidity)
                val moved = receipt.uidMapping.values.map(remoteDestFolder::getMessage)
                remoteDestFolder.setFlags(moved, setOf(Flag.SEEN), true)
                receipt.uidMapping
            } else if (isCopy) {
                remoteSrcFolder.copyMessages(messages, remoteDestFolder)
            } else {
                remoteSrcFolder.moveMessages(messages, remoteDestFolder)
            }
        } finally {
            remoteSrcFolder?.close()
            remoteDestFolder?.close()
        }
    }
}

private fun positiveUid(text: String) = text.toLongOrNull()?.takeIf { it in 1..0xFFFF_FFFFL }

internal fun ImapFolder.checkReplayUidValidity(expected: Long?) {
    if (expected == null) return
    val actual = getUidValidity() ?: throw MessagingException("Server did not report UIDVALIDITY")
    if (expected <= 0 || actual != expected) throw PendingMailboxChanged()
}
