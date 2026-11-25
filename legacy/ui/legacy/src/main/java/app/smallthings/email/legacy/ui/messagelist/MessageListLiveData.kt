package app.smallthings.email.legacy.ui.messagelist

import androidx.lifecycle.LiveData
import app.smallthings.email.compat.legacy.mailstore.MessageListChangedListener
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.search.getLegacyAccounts
import kotlinx.coroutines.CancellationException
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
) : LiveData<MessageListLoadResult>() {

    private var refreshJob: Job? = null

    override fun onActive() {
        super.onActive()

        val refreshes = Channel<Unit>(Channel.CONFLATED)
        val listener = MessageListChangedListener { refreshes.trySend(Unit) }
        refreshJob = coroutineScope.launch(Dispatchers.Main) {
            try {
                try {
                    val accounts = withContext(ioDispatcher) { config.search.getLegacyAccounts(accountManager) }
                    accounts.forEach { account -> messageListRepository.addListener(account.id, listener) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    value = MessageListLoadResult.Failed
                    return@launch
                }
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
