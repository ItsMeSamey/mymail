package app.smallthings.email.legacy.ui.messagelist

import androidx.lifecycle.LiveData
import app.smallthings.email.compat.legacy.mailstore.MessageListChangedListener
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.search.getLegacyAccounts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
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
    private val owner = InboxPublication()

    override fun onActive() {
        super.onActive()

        val ticket = owner.issue(force = true, equal = false)
        check(ticket != 0L)
        val refreshes = Channel<Unit>(Channel.CONFLATED)
        val listener = MessageListChangedListener { refreshes.trySend(Unit) }
        val task = coroutineScope.launch(Dispatchers.Main, start = CoroutineStart.LAZY) {
            try {
                try {
                    val accounts = withContext(ioDispatcher) { config.search.getLegacyAccounts(accountManager) }
                    for (account in accounts) {
                        coroutineContext.ensureActive()
                        if (!owner.owns(ticket)) return@launch
                        messageListRepository.addListener(account.id, listener)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A registration hook can cancel the scope before failing;
                    // an unchanged view ticket is not proof the job is alive.
                    coroutineContext.ensureActive()
                    if (owner.owns(ticket)) value = MessageListLoadResult.Failed
                    return@launch
                }
                coroutineContext.ensureActive()
                if (!owner.owns(ticket)) return@launch
                refreshes.trySend(Unit)
                // Sync can notify once per message; retain at most one pending mailbox reload.
                for (refresh in refreshes) {
                    if (!owner.owns(ticket)) return@launch
                    val result = withContext(ioDispatcher) { messageListLoader.getMessageList(config) }
                    coroutineContext.ensureActive()
                    if (!owner.owns(ticket)) return@launch
                    value = result
                }
            } finally {
                messageListRepository.removeListener(listener)
                refreshes.close()
            }
        }
        refreshJob = task
        task.start()
    }

    override fun onInactive() {
        super.onInactive()
        owner.detach()
        val previous = refreshJob
        refreshJob = null
        previous?.cancel()
    }
}
