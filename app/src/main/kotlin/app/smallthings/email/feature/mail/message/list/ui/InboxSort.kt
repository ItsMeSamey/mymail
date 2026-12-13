package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.legacy.LegacyMail

/** Android wire adapter. SortType order matches SortField::ANDROID_FIELDS. */
internal object InboxSort {
    private external fun change(current: Int, ascending: Boolean, requested: Int, saved: Int): Int

    private external fun order(field: Int, ascending: Boolean, dateAscending: Boolean, keys: IntArray): String?

    class Plan(val sql: String, val comparator: Comparator<MessageListItem>)

    /** Bind Rust's ordered keys to JVM accessors once per load. Leave Unicode
     * collation and stable sorting to the platform; no JNI calls during sorting. */
    fun plan(config: MessageListConfig): Plan {
        MailNativeLibrary.load()
        val keys = IntArray(3)
        val sql = checkNotNull(order(config.sortType.ordinal, config.sortAscending, config.sortDateAscending, keys))
        fun accessor(key: Int): Comparator<MessageListItem> {
            val comparator: Comparator<MessageListItem> = when (kotlin.math.abs(key)) {
                1 -> compareBy { it.messageDate }
                2 -> compareBy { it.internalDate }
                3 -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.subject.orEmpty() }
                4 -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName.toString() }
                5 -> compareBy { config.sortOverrides[it.messageReference]?.isRead ?: it.isRead }
                6 -> compareBy { config.sortOverrides[it.messageReference]?.isStarred ?: it.isStarred }
                7 -> compareBy { it.hasAttachments }
                8 -> compareBy { it.databaseId }
                else -> error("Invalid inbox ordering key")
            }
            return if (key < 0) comparator.reversed() else comparator
        }
        var comparator = accessor(keys[0])
        for (index in 1 until keys.size) {
            if (keys[index] == 0) break
            comparator = comparator.then(accessor(keys[index]))
        }
        return Plan(sql, comparator)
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
