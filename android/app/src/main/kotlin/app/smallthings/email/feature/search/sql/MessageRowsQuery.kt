package app.smallthings.email.feature.search.sql

import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.legacy.message.extractors.PreviewResult.PreviewType
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.core.common.mail.LocalDownloadFlags
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.search.legacy.SearchConditionTreeNode
import app.smallthings.email.feature.search.legacy.SearchConditionTreeNode.Operator
import app.smallthings.email.feature.search.legacy.api.MessageSearchField
import app.smallthings.email.feature.search.legacy.api.SearchAttribute
import app.smallthings.email.feature.search.legacy.api.SearchFieldType

/** Native SQL and its bound arguments for one account and one cursor projection. */
class MessageRowsQuery private constructor(
    internal val accountId: AccountId,
    internal val grouped: Boolean,
    internal val sql: String,
    internal val arguments: Array<String>,
    internal val visibleLimit: Int? = null,
) {
    // Apply after the account cache filters transiently hidden messages, not as SQL LIMIT.
    internal fun limitVisibleRows(limit: Int): MessageRowsQuery {
        require(limit > 0)
        return MessageRowsQuery(accountId, grouped, sql, arguments, limit)
    }
    internal companion object {
        fun fromTape(
            accountId: AccountId, grouped: Boolean, order: String, tape: String, arguments: ArrayList<String>,
        ): MessageRowsQuery {
            val sql = LocalQuery.boundStatement(if (grouped) 48 else 47, tape, order, arguments)
            return MessageRowsQuery(accountId, grouped, sql, arguments.toTypedArray())
        }

        fun forThread(accountId: AccountId, root: Long, order: String): MessageRowsQuery =
            fromTape(accountId, false, order, "11threads.root\u0000", arrayListOf(root.toString()))

        /** Raw, trusted predicates used by existing direct MessageStore clients. */
        fun fromPredicate(
            accountId: AccountId, grouped: Boolean, order: String, where: String, arguments: Array<String>,
        ): MessageRowsQuery = MessageRowsQuery(
            accountId, grouped, LocalQuery.statement(if (grouped) 4 else 3, where, order), arguments,
        )
    }
}

/** Only schema metadata crosses JNI; every user value remains a bound argument. */
class SqlWhereClause private constructor(val selection: String, val selectionArgs: List<String>) {
    class Builder {
        private var root: SearchConditionTreeNode? = null
        private var pin: Pair<String, Long>? = null
        private var unifiedFolderId: Long? = null
        internal fun withinUnifiedFolder(id: Long?) = apply { unifiedFolderId = id }
        fun withConditions(node: SearchConditionTreeNode?) = apply { root = node }
        internal fun withPinnedMessage(uid: String, folderId: Long) = apply { pin = uid to folderId }
        fun build() = compile(0)
        internal fun counts() = compile(1)

        internal fun messageRows(accountId: AccountId, grouped: Boolean, order: String): MessageRowsQuery =
            encode(allowPin = true) { tape, arguments ->
                MessageRowsQuery.fromTape(accountId, grouped, order, tape, arguments)
            }

        private fun compile(kind: Int): SqlWhereClause = encode(allowPin = kind == 0) { tape, arguments ->
            SqlWhereClause(LocalQuery.boundStatement(kind, tape, "", arguments), arguments)
        }

        private inline fun <T> encode(allowPin: Boolean, finish: (String, ArrayList<String>) -> T): T {
            val tape = StringBuilder()
            val arguments = ArrayList<String>()
            pin?.let { (uid, folder) ->
                require(allowPin) { "Reader pins are only valid for message rows" }
                tape.append('P')
                arguments.add(uid)
                arguments.add(folder.toString())
            }
            val folder = unifiedFolderId
            if (folder != null) tape.append('U')
            val prefixLength = tape.length
            val stack = ArrayDeque<SearchConditionTreeNode?>()
            stack.addLast(root)
            while (stack.isNotEmpty()) {
                require(tape.length - prefixLength < 1_048_576) { "Search expression too large" }
                val node = stack.removeLast()
                if (node == null) {
                    tape.append('T')
                    continue
                }
                when (node.operator) {
                    Operator.AND, Operator.OR -> {
                        tape.append(if (node.operator == Operator.AND) 'A' else 'O')
                        stack.addLast(node.right)
                        stack.addLast(node.left)
                    }
                    Operator.NOT -> {
                        tape.append('N')
                        stack.addLast(node.left)
                    }
                    Operator.CONDITION -> {
                        val term = checkNotNull(node.condition)
                        val field = term.field
                        if (folder != null && field == MessageSearchField.INTEGRATE) {
                            tape.append('I')
                            continue
                        }
                        val name = when (field.fieldType) {
                            SearchFieldType.TEXT -> { tape.append('0'); field.fieldName }
                            SearchFieldType.NUMBER -> { tape.append('1'); field.fieldName }
                            SearchFieldType.CUSTOM -> { tape.append('2'); field.customQueryTemplate.orEmpty() }
                        }
                        require('\u0000' !in name)
                        tape.append(when (term.attribute) {
                            SearchAttribute.CONTAINS -> '0'
                            SearchAttribute.EQUALS -> '1'
                            SearchAttribute.NOT_EQUALS -> '2'
                        }).append(name).append('\u0000')
                        arguments.add(term.value)
                    }
                }
            }
            if (folder != null) arguments.add(folder.toString())
            return finish(tape.toString(), arguments)
        }
    }
}

internal object LocalQuery {
    const val THREAD_ROWS = 2
    const val UID_ROWS = 10
    const val LIVE_SLOTS = 11
    const val MISSING_UIDS = 12
    const val ALL_ROWS = 13
    const val LIVE_ROWS = 14
    const val ANY_ID = 15
    const val LIVE_ID = 16
    const val NOTIFICATIONS = 17

    private external fun queryV2(kind: Int, source: String, extra: String, patterns: ByteArray?): String?

    fun statement(kind: Int, source: String = "", extra: String = "", patterns: ByteArray? = null): String {
        MailNativeLibrary.load()
        return requireNotNull(queryV2(kind, source, extra, patterns)) { "Invalid local search expression" }
    }

    // queryV2 projects one typed cell; never coerce an integer marker to text.
    fun previewType(row: Cursor, column: Int): PreviewType = when (row.getType(column)) {
        Cursor.FIELD_TYPE_STRING -> PreviewType.TEXT
        Cursor.FIELD_TYPE_INTEGER -> when (row.getLong(column)) {
            0L -> PreviewType.NONE
            1L -> PreviewType.ENCRYPTED
            else -> PreviewType.ERROR
        }
        else -> PreviewType.ERROR
    }

    fun boundStatement(kind: Int, source: String, extra: String, arguments: ArrayList<String>): String {
        val patterns = ByteArray(arguments.size)
        val sql = statement(kind, source, extra, patterns)
        for (i in patterns.indices) if (patterns[i].toInt() == 1) arguments[i] = "%${arguments[i]}%"
        return sql
    }

    private external fun restoreBodyPlanV1(): ByteArray

    fun restoreBodyPlan(): ByteArray {
        MailNativeLibrary.load()
        return restoreBodyPlanV1().also { check(it.size == 40) }
    }

    private external fun localLoadPlanV1(): ByteArray

    private val localLoadPlan by lazy {
        MailNativeLibrary.load()
        localLoadPlanV1().also { check(it.size == 19) }
    }

    fun localLoadMode(mode: Int): Int = localLoadPlan[mode].toInt()

    fun localLoadFinish(mode: Int, last: Boolean, current: Boolean): Int =
        localLoadPlan[3 + (mode shl 2) + (if (last) 1 else 0) + (if (current) 2 else 0)].toInt()

    fun localLoadStamp(loaded: Boolean, expected: Boolean): Int =
        localLoadPlan[15 + (if (loaded) 1 else 0) + (if (expected) 2 else 0)].toInt()

    private external fun copyPartsV2(root: Long, first: Long, metadata: LongArray): Boolean

    fun planCopyParts(root: Long, first: Long, metadata: LongArray): Boolean {
        MailNativeLibrary.load()
        return copyPartsV2(root, first, metadata)
    }

    private val transfers by lazy { Array(8) { offset -> lazy { statement(18 + offset) } } }
    fun transferSql(kind: Int): String = transfers[kind - 18].value
    val partStructure by lazy { statement(26) }
    val copyPart by lazy { statement(27) }
    val transferHeaders by lazy { statement(50) }

    private external fun flagsV1(text: String?, columns: Int, mode: Int): Int

    private external fun changeFlagsV1(value: String, name: String, set: Boolean): String?

    fun changeFlags(text: String?, flag: Flag, set: Boolean): String {
        MailNativeLibrary.load()
        return requireNotNull(changeFlagsV1(text.orEmpty(), flag.name, set)) { "Unknown persisted message flag" }
    }

    private fun mask(value: String?, columns: Int, mode: Int): Int {
        MailNativeLibrary.load()
        val bits = flagsV1(value?.takeUnless(String::isBlank), columns, mode)
        require(bits >= 0) { "Unknown persisted message flag" }
        return bits
    }

    fun displayMask(text: String): Int = mask(text, 0, 1)

    // Raw Android Cursor coercion is deliberate. SQLite CAST can differ for corrupt
    // real/text/blob legacy cells. Rust owns all precedence, not cursor conversion.
    private val envelopeFlagBits = intArrayOf(1, 2, 8, 4, 64) // deleted/read/flagged/answered/forwarded
    private val dedicatedActionWord = envelopeFlagBits.fold(0) { bits, flag -> bits or flag } shl 16

    fun envelopeFlagActions(row: Cursor, textColumn: Int, firstDedicated: Int): Int {
        var columns = dedicatedActionWord
        for (i in envelopeFlagBits.indices) if (row.getInt(firstDedicated + i) == 1) {
            columns = columns or envelopeFlagBits[i]
        }
        val text = row.getString(textColumn)
        return if (text.isNullOrEmpty()) columns else mask(text, columns, 3)
    }
    fun flagAt(bit: Int): Flag = Flag.entries[bit]
    fun readFlags(text: String?, columns: Int = 0): MutableSet<Flag> {
        var bits = mask(text, columns, 0)
        val flags = java.util.EnumSet.noneOf(Flag::class.java)
        while (bits != 0) {
            flags.add(flagAt(bits.countTrailingZeroBits()))
            bits = bits and (bits - 1)
        }
        return flags
    }

    fun downloadState(text: String?, deleted: Int) = LocalDownloadFlags.entries[mask(text, deleted, 2)]

    val messageUid by lazy { statement(30) }
    val serverUids by lazy { statement(32) }
    val effectiveDates by lazy { statement(33) }
    val present by lazy { statement(34) }
    val storedFlags by lazy { statement(35) }
    val oldest by lazy { statement(36) }
    val headers by lazy { statement(37) }
    val publishFlags by lazy { statement(38) }
    val currentFlags by lazy { statement(41) }
    val updateFlags by lazy { statement(42) }

    val visibleFolders by lazy { statement(5) }
    val allFolders by lazy { statement(6) }
    val accountCounts by lazy { statement(7) }
    val folderCount by lazy { statement(8) }
    val folderUnread by lazy { statement(9) }

    private external fun clearDownloadV1(input: String): String?
    fun clearDownload(input: String?): String {
        if (input.isNullOrEmpty()) return ""
        MailNativeLibrary.load()
        return checkNotNull(clearDownloadV1(input))
    }

    private external fun labelV1(input: String): String?
    fun folderLabel(name: String): String {
        if ('[' !in name) return name
        MailNativeLibrary.load()
        return checkNotNull(labelV1(name))
    }
}

internal enum class FolderSql {
    BY_ID, BY_SERVER, ALL, REMOTE, NAMESPACES, ID, SERVER, EXISTS, HAS_PUSH, HAS_PENDING,
    CREATE, CHANGE, SETTINGS, SNAPSHOT, RESET_LIMITS, NO_PUSH, CHECKPOINT,
    PATCH, IN_TOP_GROUP, PUSH, STATUS, MORE, LIMIT, NAME, TYPE,
    ACCOUNT_TEXT, ACCOUNT_NUMBER, SET_ACCOUNT_TEXT, SET_ACCOUNT_NUMBER,
    FOLDER_TEXT, FOLDER_NUMBER, SET_FOLDER_TEXT, SET_FOLDER_NUMBER, INBOX_FACTS, REMOTE_PUSH;

    val sql by lazy { LocalQuery.statement(43, name) }
}

/** Cached native plans. Values never become part of a statement. */
internal enum class StoreSql {
    ALL, FIRST, NEXT, SUCCESSORS, ONE, ENQUEUE, REPLACE, BIND_REVIEW, DISCARD, REMOVE, CLEAR,
    MARK, READ_EMPTY_REVIEW, MARK_EMPTY_REVIEW, FORGET_EMPTY_REVIEW, CLEAR_EMPTY_REVIEWS,
    TARGETS, UNREAD, CHANGE_UID, SUPERSEDE, LOCAL_ROWS, DELETED_ROWS, OPTIMIZE, FLAGS,
    REPAIR_GMAIL_LABEL, NEXT_PART_ID, PART_ID_IN_USE;

    val sql by lazy { LocalQuery.statement(49, name) }

    fun insert(db: SQLiteDatabase, vararg args: Any?): Long = bound(db, args) { it.executeInsert() }
    fun change(db: SQLiteDatabase, vararg args: Any?): Int = bound(db, args) { it.executeUpdateDelete() }

    private inline fun <T> bound(db: SQLiteDatabase, args: Array<out Any?>, perform: (SQLiteStatement) -> T): T =
        db.compileStatement(sql).use { statement ->
            args.forEachIndexed { index, value -> DatabaseUtils.bindObjectToProgram(statement, index + 1, value) }
            perform(statement)
        }
}
