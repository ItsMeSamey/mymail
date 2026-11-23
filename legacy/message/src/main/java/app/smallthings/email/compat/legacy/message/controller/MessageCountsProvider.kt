package app.smallthings.email.compat.legacy.message.controller

import kotlinx.coroutines.flow.Flow
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.feature.search.legacy.SearchAccount

interface MessageCountsProvider {
    fun getMessageCounts(accountId: AccountId): MessageCounts
    fun getMessageCounts(searchAccount: SearchAccount): MessageCounts
    fun getMessageCounts(search: LocalMessageSearch): MessageCounts
    fun getMessageCountsFlow(search: LocalMessageSearch): Flow<MessageCounts>
    fun getUnreadMessageCount(accountId: AccountId, folderId: Long): Int
}

data class MessageCounts(val unread: Int, val starred: Int)
