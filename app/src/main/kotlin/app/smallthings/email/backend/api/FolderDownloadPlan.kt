package app.smallthings.email.legacy.backend.api

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.LocalDownloadFlags
import app.smallthings.email.legacy.mail.Message
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.store.imap.ImapMessage
import app.smallthings.email.legacy.mail.store.pop3.Pop3Message

/** Applies the portable planner's ordered actions to the protocol adapter's message objects. */
internal object FolderDownloadPlan {
    private const val REMOTE_DELETED = 8
    private const val REMOTE_PARTIAL = 16
    private const val REMOTE_FULL = 32

    private const val SKIP = 0
    private const val FETCH = 1
    private const val REFRESH_FLAGS = 2
    private const val SAVE_PARTIAL = 3
    private const val SAVE_FULL = 4

    private external fun actions(pop3: Boolean, rows: ByteArray)
    private external fun imapOrder(rows: LongArray)

    // Saving an already retrieved POP body and notifying listeners can change the state of later
    // messages. Query each subsequent row at the original point and reuse the same native policy.
    private val popActions by lazy { policyTable(true) }
    private val imapActions by lazy { policyTable(false) }

    private fun policyTable(pop3: Boolean): ByteArray {
        MailNativeLibrary.load()
        return ByteArray(64) { it.toByte() }.also { actions(pop3, it) }
    }

    private fun remoteFacts(message: Message, pop3: Boolean): Int {
        if (message.isSet(Flag.DELETED)) return REMOTE_DELETED
        if (!pop3) return 0
        var facts = 0
        if (message.isSet(Flag.X_DOWNLOADED_PARTIAL)) facts = REMOTE_PARTIAL
        if (message.isSet(Flag.X_DOWNLOADED_FULL)) facts = facts or REMOTE_FULL
        return facts
    }

    fun imap(
        messages: List<ImapMessage>, folder: BackendFolder,
        onFetch: (ImapMessage) -> Unit, onRefresh: (ImapMessage) -> Unit,
    ) = classify(messages, folder, onFetch, onRefresh, null)

    fun pop3(
        messages: List<Pop3Message>, folder: BackendFolder,
        onFetch: (Pop3Message) -> Unit, onRefresh: (Pop3Message) -> Unit,
        onSave: (Pop3Message, MessageDownloadState) -> Unit,
    ) = classify(messages, folder, onFetch, onRefresh, onSave)

    private fun <M : Message> classify(
        messages: List<M>,
        folder: BackendFolder,
        onFetch: (M) -> Unit,
        onRefresh: (M) -> Unit,
        onSavePop3: ((M, MessageDownloadState) -> Unit)?,
    ) {
        if (messages.isEmpty()) return
        val pop3 = onSavePop3 != null
        val facts = ByteArray(messages.size) { remoteFacts(messages[it], pop3).toByte() }
        val immediateEffects = pop3 && facts.any { it.toInt() and (REMOTE_PARTIAL or REMOTE_FULL) != 0 }
        if (immediateEffects || messages.size == 1) {
            val table = if (pop3) popActions else imapActions
            for (message in messages) {
                val remote = remoteFacts(message, pop3)
                val local = when {
                    remote == REMOTE_DELETED -> null
                    !immediateEffects -> folder.getMessageFlagsOrNull(message.uid)
                    folder.isMessagePresent(message.uid) -> folder.getMessageFlags(message.uid)
                    else -> null
                }
                val stored = local?.let { LocalDownloadFlags.from(it).wire } ?: 0
                dispatch(table[remote or stored], message, onFetch, onRefresh, onSavePop3)
            }
            return
        }
        val readIds = ArrayList<String>(messages.size)
        for (i in messages.indices) {
            if (facts[i].toInt() != REMOTE_DELETED) readIds.add(messages[i].uid)
        }
        val local = if (readIds.isEmpty()) emptyArray() else folder.getDownloadFlags(readIds)
        var readIndex = 0
        for (i in messages.indices) {
            val remote = facts[i].toInt()
            if (remote != REMOTE_DELETED) {
                facts[i] = (remote or (local[readIndex++]?.wire ?: 0)).toByte()
            }
        }
        MailNativeLibrary.load()
        actions(pop3, facts)
        for (i in messages.indices) dispatch(facts[i], messages[i], onFetch, onRefresh, onSavePop3)
    }

    private fun <M : Message> dispatch(
        action: Byte, message: M, onFetch: (M) -> Unit, onRefresh: (M) -> Unit,
        onSavePop3: ((M, MessageDownloadState) -> Unit)?,
    ) {
        when (action.toInt()) {
            SKIP -> Unit
            FETCH -> onFetch(message)
            REFRESH_FLAGS -> onRefresh(message)
            SAVE_PARTIAL -> checkNotNull(onSavePop3)(message, MessageDownloadState.PARTIAL)
            SAVE_FULL -> checkNotNull(onSavePop3)(message, MessageDownloadState.FULL)
            else -> error("Invalid folder download action")
        }
    }

    fun newestImapFirst(
        messages: List<ImapMessage>, limit: Int = 0, newestFirst: Boolean = false,
    ): List<ImapMessage> {
        val count = if (limit > 0) minOf(limit, messages.size) else messages.size
        // RealImapFolder already emits newest first. Filtering the input retains that order.
        if (newestFirst || messages.size < 2) return if (count == messages.size) messages else messages.subList(0, count)
        // A folder search can already have been ordered by this planner. Check one UID per
        // row before allocating a native buffer, retaining the original order for equal UIDs.
        var previousUid = 0xffff_ffffL
        val alreadyOrdered = messages.all { message ->
            val uid = message.uid?.toLongOrNull() ?: return@all false
            if (uid !in 1..previousUid) return@all false
            previousUid = uid
            true
        }
        if (alreadyOrdered) return if (count == messages.size) messages else messages.subList(0, count)

        val rows = LongArray(messages.size)
        var validUids = true
        for (i in messages.indices) {
            val uid = messages[i].uid?.toLongOrNull()
            if (uid == null || uid !in 1..0xffff_ffffL) {
                validUids = false
                break
            }
            rows[i] = (uid shl 32) or i.toLong()
        }
        if (validUids) {
            val sorted = try {
                MailNativeLibrary.load()
                imapOrder(rows)
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            }
            if (sorted) return List(count) { messages[rows[it].toInt()] }
        }
        return messages.sortedByDescending { it.uid?.toLongOrNull() }.subList(0, count)
    }
}
