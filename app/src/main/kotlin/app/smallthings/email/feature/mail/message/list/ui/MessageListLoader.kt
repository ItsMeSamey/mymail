package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import app.smallthings.email.legacy.contacts.ContactLetterBitmapCreator
import app.smallthings.email.legacy.helper.MessageHelper
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.mailstore.MessageColumns
import app.smallthings.email.legacy.search.conditionsFor
import app.smallthings.email.legacy.search.folderIdFor
import app.smallthings.email.legacy.search.getLegacyAccounts
import app.smallthings.email.legacy.search.unifiedFolderRole
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.mail.folder.api.OutboxFolderManager
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.feature.search.legacy.api.MessageSearchField
import app.smallthings.email.feature.search.legacy.SearchConditionTreeNode
import app.smallthings.email.feature.search.sql.SqlWhereClause
import app.smallthings.email.legacy.ui.messageview.MessageReaderMailbox
import app.smallthings.email.legacy.ui.messageview.MessageReaderPage
import kotlinx.coroutines.CancellationException

@Suppress("LongParameterList")
class MessageListLoader(
    private val accountManager: LegacyAccountManager,
    private val localStoreProvider: LocalStoreProvider,
    private val messageListRepository: MessageListRepository,
    private val messageHelper: MessageHelper,
    private val outboxFolderManager: OutboxFolderManager,
    private val contactLetterBitmapCreator: ContactLetterBitmapCreator,
) {

    fun getMessageList(config: MessageListConfig): MessageListLoadResult {
        return try {
            getMessageListInfo(config)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            MessageListLoadResult.Failed
        }
    }

    private fun getMessageListInfo(config: MessageListConfig): MessageListInfo {
        val accounts = config.search.getLegacyAccounts(accountManager)
        val plan = InboxSort.plan(config)
        val messageListItems = accounts
            .flatMap { account -> loadMessageListForAccount(account, config, plan.sql) }
            .sortedWith(plan.comparator)

        val folders = loadFolders(accounts, config.search)
        val hasUnsyncedFolders = messageListItems.isEmpty() &&
            folders.orEmpty().any { folder -> !folder.isLocalOnly && folder.lastChecked == 0L }
        val singleRemoteFolder = folders?.singleOrNull()?.takeIf { config.search.folderIds.size == 1 && !it.isLocalOnly }
        val hasMoreMessages = when (singleRemoteFolder?.moreMessages) {
            MoreMessages.TRUE -> true
            // Increasing the visible limit before the first sync would fetch an extra page.
            MoreMessages.UNKNOWN -> !hasUnsyncedFolders
            MoreMessages.FALSE, null -> false
        }
        val hasRemoteFolders = folders?.any { folder -> !folder.isLocalOnly } ?: true

        return MessageListInfo(
            messageListItems, hasMoreMessages, hasUnsyncedFolders, hasRemoteFolders, config.showingThreadedList,
            remoteFolderTargets = folders.orEmpty().filterNot { it.isLocalOnly }.associate { it.accountId to it.databaseId },
        )
    }

    /**
     * Loads the folders the message list shows, or returns `null` if it shows neither a single folder nor a unified
     * folder.
     */
    private fun loadFolders(accounts: List<LegacyAccount>, search: LocalMessageSearch): List<LocalFolder>? {
        val unifiedFolderRole = search.unifiedFolderRole
        val folderIds = when {
            unifiedFolderRole != null -> accounts.mapNotNull { account ->
                account.folderIdFor(unifiedFolderRole, outboxFolderManager)?.let { folderId -> account to folderId }
            }

            accounts.size == 1 && search.folderIds.size == 1 -> listOf(accounts[0] to search.folderIds[0])
            else -> return null
        }

        return folderIds.map { (account, folderId) ->
            localStoreProvider.getInstance(account.id).getFolder(folderId).apply { open() }
        }
    }

    private fun loadMessageListForAccount(
        account: LegacyAccount,
        config: MessageListConfig,
        sortOrder: String,
    ): List<MessageListItem> {
        val accountId = account.id
        val conditions = config.search.conditionsFor(account, outboxFolderManager) ?: return emptyList()
        val threadId = getThreadId(config.search)
        val mapper = MessageListItemMapper(
            messageHelper,
            account,
            contactLetterBitmapCreator = contactLetterBitmapCreator,
        )

        return when {
            threadId != null -> {
                messageListRepository.getThread(accountId, threadId, sortOrder, mapper)
            }

            config.showingThreadedList -> {
                val (selection, selectionArgs) = buildSelection(account, config, conditions)
                messageListRepository.getThreadedMessages(accountId, selection, selectionArgs, sortOrder, mapper)
            }

            else -> {
                val (selection, selectionArgs) = buildSelection(account, config, conditions)
                messageListRepository.getMessages(accountId, selection, selectionArgs, sortOrder, mapper)
            }
        }
    }

    private fun buildSelection(
        account: LegacyAccount,
        config: MessageListConfig,
        conditions: SearchConditionTreeNode,
    ): Pair<String, Array<String>> {
        val query = StringBuilder()
        val queryArgs = mutableListOf<String>()

        val activeMessage = config.activeMessage
        val selectActive = activeMessage != null && activeMessage.accountId == account.id
        if (selectActive && activeMessage != null) {
            query.append("(${MessageColumns.UID} = ? AND ${MessageColumns.FOLDER_ID} = ?) OR (")
            queryArgs.add(activeMessage.uid)
            queryArgs.add(activeMessage.folderId.toString())
        }

        val whereClause = SqlWhereClause.Builder()
            .withConditions(conditions)
            .build()

        query.append(whereClause.selection)
        queryArgs.addAll(whereClause.selectionArgs)

        if (selectActive) {
            query.append(')')
        }

        val selection = query.toString()
        val selectionArgs = queryArgs.toTypedArray()

        return selection to selectionArgs
    }

    private fun getThreadId(search: LocalMessageSearch): Long? {
        return search.leafSet.firstOrNull {
            it.condition?.field == MessageSearchField.THREAD_ID
        }?.condition?.value?.toLong()
    }
}

sealed interface MessageListLoadResult {
    data object Failed : MessageListLoadResult
}

/**
 * A successfully loaded message list.
 *
 * @property messageListItems The messages to show, sorted.
 * @property hasMoreMessages `true` if the folder has more messages on the server that can be loaded. Only set for a
 *   single folder that isn't local-only.
 * @property hasUnsyncedFolders `true` if the message list is empty and at least one of the folders it shows has never
 *   been synchronized with the server.
 * @property hasRemoteFolders `false` if all folders the message list shows are local-only, like the outbox, so there's
 *   nothing to synchronize.
 */
data class MessageListInfo(
    val messageListItems: List<MessageListItem>,
    val hasMoreMessages: Boolean,
    val hasUnsyncedFolders: Boolean,
    val hasRemoteFolders: Boolean,
    val showingThreadedList: Boolean,
    val remoteFolderTargets: Map<AccountId, Long> = emptyMap(),
) : MessageListLoadResult {
    // Construct with the successful, sorted result on the loader dispatcher. A reader can then mount
    // the selected page and both neighbors without scanning the mailbox in the row-click handler.
    internal val readerMailbox = MessageReaderMailbox(
        messageListItems.map { MessageReaderPage(it.messageReference, it.uniqueId) },
    )
}
