package app.smallthings.email.legacy.ui.messagelist

import androidx.lifecycle.Observer
import app.smallthings.email.compat.legacy.mailstore.MessageListChangedListener
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Test
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class MessageListLiveDataTest : RobolectricTest() {
    @Test
    fun repositoryUpdatesCoalesceAndStopWhenListBecomesInactive() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val accountId = AccountIdFactory.of("6b84207b-25de-4dab-97c3-953bbf03fec6")
        val account = mock<LegacyAccount>()
        whenever(account.id).thenReturn(accountId)
        val accountManager = mock<LegacyAccountManager>()
        whenever(accountManager.findAll()).thenReturn(listOf(account))
        val config = MessageListConfig(
            search = LocalMessageSearch().apply { addAccountId(accountId) },
            showingThreadedList = false,
            sortType = SortType.SORT_DATE,
            sortAscending = false,
            sortDateAscending = false,
            activeMessage = null,
            sortOverrides = emptyMap(),
        )
        val loader = mock<MessageListLoader>()
        whenever(loader.getMessageList(config)).thenReturn(
            MessageListInfo(emptyList(), hasMoreMessages = false, hasUnsyncedFolders = false, hasRemoteFolders = true),
        )
        val repository = mock<MessageListRepository>()
        val subject = MessageListLiveData(loader, accountManager, repository, backgroundScope, config, dispatcher)
        val observer = Observer<MessageListInfo> {}

        try {
            subject.observeForever(observer)
            runCurrent()
            val listener = argumentCaptor<MessageListChangedListener>().run {
                verify(repository).addListener(eq(accountId), capture())
                firstValue
            }
            verify(loader).getMessageList(config)

            repeat(100) { listener.onMessageListChanged() }
            runCurrent()
            // The first update resumes the waiting receiver. The remaining 99 share one pending refresh.
            verify(loader, times(3)).getMessageList(config)

            subject.removeObserver(observer)
            listener.onMessageListChanged()
            runCurrent()
            verify(repository).removeListener(listener)
            verify(loader, times(3)).getMessageList(config)
        } finally {
            subject.removeObserver(observer)
            runCurrent()
            Dispatchers.resetMain()
        }
    }
}
