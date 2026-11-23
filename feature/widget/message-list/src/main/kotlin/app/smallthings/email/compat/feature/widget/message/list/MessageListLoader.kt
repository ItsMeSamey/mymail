package app.smallthings.email.compat.feature.widget.message.list

import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.mailstore.MessageColumns
import app.smallthings.email.legacy.search.conditionsFor
import app.smallthings.email.legacy.search.getLegacyAccounts
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.core.preference.display.visualSettings.message.list.MessageListPreferencesManager
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.search.legacy.SearchConditionTreeNode
import app.smallthings.email.feature.search.legacy.sql.SqlWhereClause
import app.smallthings.email.legacy.logging.Log

private const val TAG = "MessageListLoader"

internal class MessageListLoader(
    private val accountManager: LegacyAccountManager,
    private val messageListRepository: MessageListRepository,
    private val messageHelper: MessageHelper,
    private val messageListPreferencesManager: MessageListPreferencesManager,
    private val outboxFolderManager: OutboxFolderManager,
) {

    @Suppress("TooGenericExceptionCaught")
    fun getMessageList(config: MessageListConfig): List<MessageListItem> {
        return try {
            getMessageListInfo(config)
        } catch (e: Exception) {
            Log.e(TAG, e, "Error while fetching message list")

            // TODO: Return an error object instead of an empty list
            emptyList()
        }
    }

    private fun getMessageListInfo(config: MessageListConfig): List<MessageListItem> {
        val accounts = config.search.getLegacyAccounts(accountManager)
        val messageListItems = accounts
            .flatMap { account ->
                loadMessageListForAccount(account, config)
            }
            .sortedWith(config)

        return messageListItems
    }

    private fun loadMessageListForAccount(account: LegacyAccount, config: MessageListConfig): List<MessageListItem> {
        val accountId = account.id
        val conditions = config.search.conditionsFor(account, outboxFolderManager) ?: return emptyList()
        val sortOrder = buildSortOrder(config)
        val mapper = MessageListItemMapper(messageHelper, account, messageListPreferencesManager, outboxFolderManager)
        val (selection, selectionArgs) = buildSelection(conditions)

        return if (config.showingThreadedList) {
            messageListRepository.getThreadedMessages(accountId, selection, selectionArgs, sortOrder, mapper)
        } else {
            messageListRepository.getMessages(accountId, selection, selectionArgs, sortOrder, mapper)
        }
    }

    private fun buildSelection(conditions: SearchConditionTreeNode): Pair<String, Array<String>> {
        val whereClause = SqlWhereClause.Builder()
            .withConditions(conditions)
            .build()

        return whereClause.selection to whereClause.selectionArgs.toTypedArray()
    }

    private fun buildSortOrder(config: MessageListConfig): String {
        val sortColumn = when (config.sortType) {
            SortType.SORT_ARRIVAL -> MessageColumns.INTERNAL_DATE

            SortType.SORT_ATTACHMENT -> "(${MessageColumns.ATTACHMENT_COUNT} < 1)"

            SortType.SORT_FLAGGED -> "(${MessageColumns.FLAGGED} != 1)"

            // FIXME
            SortType.SORT_SENDER -> MessageColumns.SENDER_LIST

            SortType.SORT_SUBJECT -> "${MessageColumns.SUBJECT} COLLATE NOCASE"

            SortType.SORT_UNREAD -> MessageColumns.READ

            SortType.SORT_DATE -> MessageColumns.DATE
        }

        val sortDirection = if (config.sortAscending) " ASC" else " DESC"
        val secondarySort = if (config.sortType == SortType.SORT_DATE || config.sortType == SortType.SORT_ARRIVAL) {
            ""
        } else {
            if (config.sortDateAscending) {
                "${MessageColumns.DATE} ASC, "
            } else {
                "${MessageColumns.DATE} DESC, "
            }
        }

        return "$sortColumn$sortDirection, $secondarySort${MessageColumns.ID} DESC"
    }

    private fun List<MessageListItem>.sortedWith(config: MessageListConfig): List<MessageListItem> {
        val comparator = when (config.sortType) {
            SortType.SORT_DATE -> {
                compareBy(config.sortAscending) { it.sortMessageDate }
            }

            SortType.SORT_ARRIVAL -> {
                compareBy(config.sortAscending) { it.sortInternalDate }
            }

            SortType.SORT_SUBJECT -> {
                compareStringBy<MessageListItem>(config.sortAscending) { it.sortSubject.orEmpty() }
                    .thenByDate(config)
            }

            SortType.SORT_SENDER -> {
                compareStringBy<MessageListItem>(config.sortAscending) { it.displayName }
                    .thenByDate(config)
            }

            SortType.SORT_UNREAD -> {
                compareBy<MessageListItem>(config.sortAscending) { it.isRead }
                    .thenByDate(config)
            }

            SortType.SORT_FLAGGED -> {
                compareBy<MessageListItem>(!config.sortAscending) { it.sortIsStarred }
                    .thenByDate(config)
            }

            SortType.SORT_ATTACHMENT -> {
                compareBy<MessageListItem>(!config.sortAscending) { it.hasAttachments }
                    .thenByDate(config)
            }
        }.thenByDescending { it.sortDatabaseId }

        return this.sortedWith(comparator)
    }
}

private inline fun <T> compareBy(sortAscending: Boolean, crossinline selector: (T) -> Comparable<*>?): Comparator<T> {
    return if (sortAscending) {
        compareBy(selector)
    } else {
        compareByDescending(selector)
    }
}

private inline fun <T> compareStringBy(sortAscending: Boolean, crossinline selector: (T) -> String): Comparator<T> {
    return if (sortAscending) {
        compareBy(String.CASE_INSENSITIVE_ORDER, selector)
    } else {
        compareByDescending(String.CASE_INSENSITIVE_ORDER, selector)
    }
}

private fun Comparator<MessageListItem>.thenByDate(config: MessageListConfig): Comparator<MessageListItem> {
    return if (config.sortDateAscending) {
        thenBy { it.sortMessageDate }
    } else {
        thenByDescending { it.sortMessageDate }
    }
}
