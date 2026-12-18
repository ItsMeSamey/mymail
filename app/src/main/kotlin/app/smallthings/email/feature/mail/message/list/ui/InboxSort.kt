package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.legacy.LegacyMail

/** Android wire adapter. SortType order matches SortField::ANDROID_FIELDS. */
internal object InboxSort {
    const val KEEP = 0
    const val EVICT = 2
    private external fun pinChange(field: Int, size: Int, known: Boolean): Int

    fun pin(field: SortType, size: Int, known: Boolean): Int {
        MailNativeLibrary.load()
        return pinChange(field.ordinal, size, known)
    }

    private external fun change(current: Int, ascending: Boolean, requested: Int, saved: Int): Int

    private external fun order(field: Int, ascending: Boolean, dateAscending: Boolean, keys: IntArray): String?

    private external fun arrange(primary: Int, secondary: Int, facts: LongArray): Int

    class Plan(val sql: String, private val keys: IntArray, private val config: MessageListConfig) {
        fun merge(rows: MutableList<MessageListItem>): List<MessageListItem> {
            if (rows.size < 2) return rows
            val field = kotlin.math.abs(keys[0])
            if (field == 3 || field == 4) {
                // Platform Unicode collation intentionally differs from SQLite NOCASE.
                fun text(item: MessageListItem) = if (field == 3) item.subject.orEmpty() else item.displayName.toString()
                rows.sortWith { a, b ->
                    val first = String.CASE_INSENSITIVE_ORDER.compare(text(a), text(b))
                    val next = a.messageDate.compareTo(b.messageDate)
                    when {
                        first != 0 -> if (keys[0] < 0) -first else first
                        next != 0 -> if (keys[1] < 0) -next else next
                        else -> b.databaseId.compareTo(a.databaseId)
                    }
                }
                return rows
            }
            // Snapshot a pin at most once per row, never inside a comparator.
            val pins = config.sortOverrides
            val facts = LongArray(Math.multiplyExact(rows.size, 3))
            for ((index, row) in rows.withIndex()) {
                val pin = if (field in 5..6 && pins.isNotEmpty()) pins[row.messageReference] else null
                val flag = when (field) {
                    5 -> pin?.isRead ?: row.isRead
                    6 -> pin?.isStarred ?: row.isStarred
                    7 -> row.hasAttachments
                    else -> false
                }
                facts[index * 3] = if (field == 2) row.internalDate else row.messageDate
                facts[index * 3 + 1] = row.databaseId
                facts[index * 3 + 2] = index.toLong() or (if (flag) 1L shl 32 else 0L)
            }
            return when (arrange(keys[0], keys[1], facts)) {
                0 -> rows
                1 -> List(rows.size) { rows[facts[it * 3 + 2].toInt()] }
                else -> error("Invalid inbox ordering plan")
            }
        }
    }

    fun plan(config: MessageListConfig): Plan {
        MailNativeLibrary.load()
        val keys = IntArray(3)
        val sql = checkNotNull(order(config.sortType.ordinal, config.sortAscending, config.sortDateAscending, keys))
        return Plan(sql, keys, config)
    }

    @JvmInline
    value class Decision(val bits: Int) {
        val field get() = SortType.entries[bits and 7]
        val ascending get() = bits and 8 != 0
        val dateAscending get() = bits and 16 != 0
    }

    fun choose(current: SortType, ascending: Boolean, requested: SortType?, account: LegacyAccount?): Decision {
        var saved = 0
        for (field in SortType.entries) {
            if (account?.isSortAscending(field) ?: LegacyMail.isSortAscending(field)) {
                saved = saved or (1 shl field.ordinal)
            }
        }
        MailNativeLibrary.load()
        val result = change(current.ordinal, ascending, requested?.ordinal ?: -1, saved)
        check(result >= 0)
        return Decision(result)
    }
}
