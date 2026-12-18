package app.smallthings.email.compat.feature.widget.message.list

import app.smallthings.email.backend.MailNativeLibrary
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.mailstore.MessageColumns
import app.smallthings.email.legacy.search.conditionsFor
import app.smallthings.email.legacy.search.getLegacyAccounts
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.feature.search.sql.SqlWhereClause
import app.smallthings.email.legacy.logging.Log

private const val TAG = "MessageListLoader"
// Cursor.getLong() maps a missing message date to the epoch.
private const val SORT_ORDER = "COALESCE(${MessageColumns.DATE}, 0) DESC, ${MessageColumns.ID} DESC"
private val newestFirst = Comparator<MessageListItem> { left, right ->
    val dateOrder = right.sortMessageDate.compareTo(left.sortMessageDate)
    if (dateOrder != 0) dateOrder else right.sortDatabaseId.compareTo(left.sortDatabaseId)
}

internal class MessageListLoader(
    private val accountManager: LegacyAccountManager,
    private val messageListRepository: MessageListRepository,
    private val messageHelper: MessageHelper,
    private val outboxFolderManager: OutboxFolderManager,
) {

    @Suppress("TooGenericExceptionCaught")
    fun getMessageList(search: LocalMessageSearch, showingThreadedList: Boolean, maxRows: Int): List<MessageListItem> {
        require(maxRows >= 0)
        if (maxRows == 0) return emptyList()

        return try {
            val accounts = search.getLegacyAccounts(accountManager)
            if (accounts.isEmpty()) return emptyList()
            if (accounts.size == 1) {
                // The DAO's visible quota is applied after hidden rows, before
                // the mapper is called again. Its one run needs no rank buffer.
                return loadAccount(accounts[0], search, showingThreadedList, maxRows).also {
                    check(it.size <= maxRows) { "Widget DAO exceeded visible-row limit" }
                }
            }
            if (maxRows > MessageListWidgetService.SECONDARY_MAX_ROWS) {
                return loadLargeWidget(accounts, search, showingThreadedList, maxRows)
            }
            var rows = ArrayList<MessageListItem>()
            for ((index, account) in accounts.withIndex()) {
                val split = rows.size
                val incoming = loadAccount(account, search, showingThreadedList, maxRows)
                check(incoming.size <= maxRows) { "Widget DAO exceeded visible-row limit" }
                rows.addAll(incoming)
                if (rows.size > maxRows || (index > 0 && index == accounts.lastIndex)) {
                    rows = merge(rows, split, minOf(rows.size, maxRows))
                }
            }
            rows
        } catch (e: Exception) {
            Log.e(TAG, e, "Error while fetching message list")

            // TODO: Return an error object instead of an empty list
            emptyList()
        }
    }

    // The primary widget is uncapped by default. Preserve the existing
    // in-place sort and avoid a potentially mailbox-sized JNI rank copy.
    private fun loadLargeWidget(
        accounts: List<LegacyAccount>, search: LocalMessageSearch, showingThreadedList: Boolean, maxRows: Int,
    ): List<MessageListItem> {
        val rows = ArrayList<MessageListItem>()
        for ((index, account) in accounts.withIndex()) {
            rows.addAll(loadAccount(account, search, showingThreadedList, maxRows))
            if (rows.size > maxRows || (index > 0 && index == accounts.lastIndex)) {
                rows.sortWith(newestFirst)
                if (rows.size > maxRows) rows.subList(maxRows, rows.size).clear()
            }
        }
        return rows
    }

    private external fun orderV1(keys: LongArray, count: Int, split: Int, keep: Int): IntArray?

    private fun merge(rows: ArrayList<MessageListItem>, split: Int, keep: Int): ArrayList<MessageListItem> {
        if (rows.size < 2) return rows
        val keys = LongArray(2 * rows.size)
        for (index in rows.indices) {
            val row = rows[index]
            keys[2 * index] = row.sortMessageDate
            keys[2 * index + 1] = row.sortDatabaseId
        }
        MailNativeLibrary.load()
        val order = orderV1(keys, rows.size, split, keep)
        if (order == null) {
            if (keep < rows.size) rows.subList(keep, rows.size).clear()
            return rows
        }
        check(order.size == keep)
        return order.mapTo(ArrayList(keep)) { rows[it] }
    }

    private fun loadAccount(
        account: LegacyAccount,
        search: LocalMessageSearch,
        showingThreadedList: Boolean,
        maxRows: Int,
    ): List<MessageListItem> {
        val conditions = search.conditionsFor(account, outboxFolderManager) ?: return emptyList()
        val query = SqlWhereClause.Builder().withConditions(conditions.root).withinUnifiedFolder(conditions.unifiedFolderId)
            .messageRows(account.id, showingThreadedList, SORT_ORDER)
            .limitVisibleRows(maxRows)
        return messageListRepository.getMessageRows(query, MessageListItemMapper(messageHelper, account))
    }
}
