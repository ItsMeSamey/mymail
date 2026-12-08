package app.smallthings.email.compat.feature.widget.message.list

import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.compat.legacy.mailstore.MessageMapper
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.mailstore.MessageColumns
import app.smallthings.email.legacy.search.conditionsFor
import app.smallthings.email.legacy.search.getLegacyAccounts
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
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
    private val messageListPreferencesManager: MessageListPreferencesManager,
    private val outboxFolderManager: OutboxFolderManager,
) {

    @Suppress("TooGenericExceptionCaught")
    fun getMessageList(search: LocalMessageSearch, showingThreadedList: Boolean, maxRows: Int): List<MessageListItem> {
        require(maxRows >= 0)
        if (maxRows == 0) return emptyList()

        return try {
            val accounts = search.getLegacyAccounts(accountManager)
            val rows = ArrayList<MessageListItem>()
            for ((index, account) in accounts.withIndex()) {
                loadAccount(account, search, showingThreadedList, maxRows).filterNotNullTo(rows)
                // Both queries yield sorted runs. Keep the stable account order on equal date and ID.
                if (rows.size > maxRows || (index > 0 && index == accounts.lastIndex)) {
                    rows.sortWith(newestFirst)
                    if (rows.size > maxRows) rows.subList(maxRows, rows.size).clear()
                }
            }
            rows
        } catch (e: Exception) {
            Log.e(TAG, e, "Error while fetching message list")

            // TODO: Return an error object instead of an empty list
            emptyList()
        }
    }

    private fun loadAccount(
        account: LegacyAccount,
        search: LocalMessageSearch,
        showingThreadedList: Boolean,
        maxRows: Int,
    ): List<MessageListItem?> {
        val conditions = search.conditionsFor(account, outboxFolderManager) ?: return emptyList()
        val where = SqlWhereClause.Builder().withConditions(conditions).build()
        val args = where.selectionArgs.toTypedArray()
        val itemMapper = MessageListItemMapper(messageHelper, account, messageListPreferencesManager)
        // The repository hides cached deletions before calling this mapper and skips null results.
        var remaining = maxRows
        val mapper = MessageMapper { message ->
            if (remaining == 0) null else {
                remaining--
                itemMapper.map(message)
            }
        }

        return if (showingThreadedList) {
            messageListRepository.getThreadedMessages(account.id, where.selection, args, SORT_ORDER, mapper)
        } else {
            messageListRepository.getMessages(account.id, where.selection, args, SORT_ORDER, mapper)
        }
    }
}
