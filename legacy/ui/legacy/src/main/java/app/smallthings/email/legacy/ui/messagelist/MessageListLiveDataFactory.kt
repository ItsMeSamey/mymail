package app.smallthings.email.legacy.ui.messagelist

import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import kotlinx.coroutines.CoroutineScope
import app.smallthings.email.core.android.account.LegacyAccountManager

class MessageListLiveDataFactory(
    private val messageListLoader: MessageListLoader,
    private val accountManager: LegacyAccountManager,
    private val messageListRepository: MessageListRepository,
) {
    fun create(coroutineScope: CoroutineScope, config: MessageListConfig): MessageListLiveData {
        return MessageListLiveData(messageListLoader, accountManager, messageListRepository, coroutineScope, config)
    }
}
