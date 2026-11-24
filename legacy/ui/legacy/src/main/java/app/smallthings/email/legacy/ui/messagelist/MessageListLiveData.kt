package app.smallthings.email.legacy.ui.messagelist

import androidx.lifecycle.LiveData
import app.smallthings.email.compat.legacy.mailstore.MessageListChangedListener
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.search.getLegacyAccounts
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MessageListLiveData(
    private val messageListLoader: MessageListLoader,
    private val accountManager: LegacyAccountManager,
    private val messageListRepository: MessageListRepository,
    private val coroutineScope: CoroutineScope,
    val config: MessageListConfig,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : LiveData<MessageListInfo>() {

    private var refreshJob: Job? = null

    override fun onActive() {
        super.onActive()

        val refreshes = Channel<Unit>(Channel.CONFLATED)
        val listener = MessageListChangedListener { refreshes.trySend(Unit) }
        refreshJob = coroutineScope.launch(Dispatchers.Main) {
            try {
                val accountIds = withContext(ioDispatcher) { config.search.getLegacyAccounts(accountManager).map { it.id } }
                accountIds.forEach { accountId -> messageListRepository.addListener(accountId, listener) }
                refreshes.trySend(Unit)
                // Sync can notify once per message; retain at most one pending mailbox reload.
                for (refresh in refreshes) {
                    value = withContext(ioDispatcher) { messageListLoader.getMessageList(config) }
                }
            } finally {
                messageListRepository.removeListener(listener)
                refreshes.close()
            }
        }
    }

    override fun onInactive() {
        super.onInactive()
        refreshJob?.cancel()
        refreshJob = null
    }
}
