package app.smallthings.email.legacy.ui.messagelist

import android.os.Bundle
import androidx.annotation.ColorInt
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.legacy.mail.Address
import java.util.UUID

data class MessageListItem(
    val account: LegacyAccount,
    val subject: String?,
    val threadCount: Int,
    val messageDate: Long,
    val internalDate: Long,
    val displayName: CharSequence,
    val displayAddress: Address?,
    val previewText: String,
    val isMessageEncrypted: Boolean,
    val isRead: Boolean,
    val isStarred: Boolean,
    val isAnswered: Boolean,
    val isForwarded: Boolean,
    val hasAttachments: Boolean,
    val uniqueId: Long,
    val folderId: Long,
    val messageUid: String,
    val databaseId: Long,
    val threadRoot: Long,
    @get:ColorInt
    val contactColor: Int,
    val isInOutbox: Boolean = false,
    val fromAddress: Address? = null,
    val uidValidity: Long = 0,
) : MessageListViewItem {
    val messageReference: MessageReference
        get() = MessageReference(account.id, folderId, messageUid)
}

/** Stable row IDs are presentation keys, not mailbox identities. A held action
 * also needs the same local message, UID epoch and (only in grouped mode) root. */
internal fun MessageListItem.sameActionIdentity(other: MessageListItem, grouped: Boolean): Boolean =
    account.id == other.account.id && folderId == other.folderId && databaseId == other.databaseId &&
        messageUid == other.messageUid && uidValidity == other.uidValidity && (!grouped || threadRoot == other.threadRoot)

/** The original displayed rows and the scope of their batch action. A RecyclerView ID alone can be reused. */
internal class MessageListSelection(val rows: Bundle) {
    class SavedRows(
        val grouped: Boolean, val ids: LongArray, val references: Array<String>,
        val databaseIds: LongArray, val epochs: LongArray, val roots: LongArray?,
    )

    fun readRows(): SavedRows? {
        if (!rows.containsKey(THREADED)) return null
        val grouped = rows.getBoolean(THREADED)
        val ids = rows.getLongArray(IDS) ?: return null
        val references = rows.getStringArray(REFERENCES) ?: return null
        val databaseIds = rows.getLongArray(DATABASE_IDS) ?: return null
        val epochs = rows.getLongArray(EPOCHS) ?: return null
        val roots = if (grouped) rows.getLongArray(ROOTS) else null
        if (references.size != ids.size || databaseIds.size != ids.size || epochs.size != ids.size ||
            (grouped && roots?.size != ids.size)
        ) return null
        // Shape only. The Rust restore command rejects duplicate IDs before filtering.
        return SavedRows(grouped, ids, references, databaseIds, epochs, roots)
    }

    fun fitsSavedState(): Boolean {
        val references = rows.getStringArray(REFERENCES) ?: return false
        // Up to four longs, a UTF-16 Parcel string and alignment per row. Leave headroom for the rest of Home.
        return references.sumOf { 48L + it.length * 2L } <= 64 * 1024L
    }

    companion object {
        private const val THREADED = "threaded"
        private const val IDS = "ids"
        private const val REFERENCES = "references"
        private const val DATABASE_IDS = "databaseIds"
        private const val EPOCHS = "uidValidities"
        private const val ROOTS = "threadRoots"

        fun capture(selected: List<MessageListItem>, threaded: Boolean): MessageListSelection? {
            if (selected.isEmpty()) return null
            return MessageListSelection(Bundle().apply {
                putBoolean(THREADED, threaded)
                putLongArray(IDS, LongArray(selected.size) { selected[it].uniqueId })
                putStringArray(REFERENCES, Array(selected.size) { selected[it].messageReference.toIdentityString() })
                putLongArray(DATABASE_IDS, LongArray(selected.size) { selected[it].databaseId })
                putLongArray(EPOCHS, LongArray(selected.size) { selected[it].uidValidity })
                if (threaded) putLongArray(ROOTS, LongArray(selected.size) { selected[it].threadRoot })
            })
        }
    }
}

/** A large Select All survives configuration changes without putting an unbounded selection into Binder. */
internal class MessageListSelectionState {
    private var overflow: Pair<String, MessageListSelection>? = null

    fun save(out: Bundle, selection: MessageListSelection?) {
        overflow = null
        if (selection == null) return
        if (selection.fitsSavedState()) {
            out.putBundle(ROWS, selection.rows)
        } else {
            val token = UUID.randomUUID().toString()
            overflow = token to selection
            out.putString(OVERFLOW, token)
        }
    }

    fun restore(state: Bundle): MessageListSelection? {
        val retained = overflow
        overflow = null
        return state.getBundle(ROWS)?.let(::MessageListSelection)
            ?: retained?.takeIf { it.first == state.getString(OVERFLOW) }?.second
    }

    private companion object {
        const val ROWS = "selectedRowIdentities"
        const val OVERFLOW = "retainedSelectedRowIdentities"
    }
}
