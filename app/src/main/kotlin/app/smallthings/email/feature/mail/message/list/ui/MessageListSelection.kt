package app.smallthings.email.legacy.ui.messagelist

import android.os.Bundle
import java.util.UUID

/** The original displayed rows and the scope of their batch action. A RecyclerView ID alone can be reused. */
internal class MessageListSelection(val rows: Bundle) {
    fun matchingIds(threaded: Boolean?, find: (Long) -> MessageListItem?): Set<Long> {
        if (!rows.containsKey(THREADED) || rows.getBoolean(THREADED) != threaded) return emptySet()
        val ids = rows.getLongArray(IDS) ?: return emptySet()
        val references = rows.getStringArray(REFERENCES) ?: return emptySet()
        val databaseIds = rows.getLongArray(DATABASE_IDS) ?: return emptySet()
        val epochs = rows.getLongArray(EPOCHS) ?: return emptySet()
        val roots = rows.getLongArray(ROOTS)
        if (references.size != ids.size || databaseIds.size != ids.size || epochs.size != ids.size ||
            (threaded == true && roots?.size != ids.size)
        ) return emptySet()

        return buildSet {
            for ((index, id) in ids.withIndex()) {
                val current = find(id) ?: continue
                if (current.databaseId == databaseIds[index] && current.uidValidity == epochs[index] &&
                    (threaded != true || roots!![index] == current.threadRoot) &&
                    current.messageReference.toIdentityString() == references[index]
                ) add(id)
            }
        }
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
