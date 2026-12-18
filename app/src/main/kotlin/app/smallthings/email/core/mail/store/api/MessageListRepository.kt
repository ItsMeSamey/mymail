package app.smallthings.email.compat.legacy.mailstore

import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.search.sql.MessageRowsQuery

interface MessageListRepository {
    fun addListener(listener: MessageListChangedListener)
    fun addListener(accountId: AccountId, listener: MessageListChangedListener)
    fun removeListener(listener: MessageListChangedListener)
    fun notifyMessageListChanged(accountId: AccountId)

    fun <T> getMessageRows(query: MessageRowsQuery, messageMapper: MessageMapper<T>): List<T>
}
