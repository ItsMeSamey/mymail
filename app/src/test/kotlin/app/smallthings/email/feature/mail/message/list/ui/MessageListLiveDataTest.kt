package app.smallthings.email.legacy.ui.messagelist

import androidx.lifecycle.Observer
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.compat.legacy.mailstore.MessageListChangedListener
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.common.exception.MessagingException
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.feature.search.legacy.api.MessageSearchField
import app.smallthings.email.feature.search.legacy.api.SearchAttribute
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class MessageListLiveDataTest : RobolectricTest() {
    @Test
    fun exactFolderSwipeKeepsObservingRowsAndFilteredSelectionsStillReload() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val id = AccountIdFactory.create()
        val account = mock<LegacyAccount>()
        whenever(account.id).thenReturn(id)
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.findAll()).thenReturn(listOf(account))
        val search = LocalMessageSearch().apply { addAccountId(id); addAllowedFolder(42L) }
        val config = MessageListConfig(search, false, SortType.SORT_DATE, false, false, null, emptyMap())
        val repository = mock<MessageListRepository>()
        val loader = mock<MessageListLoader>()
        whenever(loader.getMessageList(any())).thenReturn(MessageListInfo(emptyList(), false, false, true, false))
        val factory = mock<MessageListLiveDataFactory>()
        whenever(factory.create(any(), any())).thenAnswer { call ->
            MessageListLiveData(loader, accounts, repository, backgroundScope, call.getArgument(1), dispatcher)
        }
        val model = MessageListViewModel(factory, mock())
        val observer = Observer<MessageListInfo> {}
        val list = model.getMessageListLiveData()
        Dispatchers.setMain(dispatcher)
        try {
            list.observeForever(observer)
            model.loadMessageList(config)
            runCurrent()
            for (uid in listOf("one", "two", "one")) {
                model.loadMessageList(config.copy(activeMessage = MessageReference(id, 42L, uid)))
                runCurrent()
            }
            verify(factory, times(1)).create(any(), any())
            verify(loader, times(1)).getMessageList(any())
            val listener = argumentCaptor<MessageListChangedListener>()
            verify(repository).addListener(eq(id), listener.capture())
            listener.firstValue.onMessageListChanged()
            runCurrent()
            verify(loader, times(2)).getMessageList(config)

            val outside = config.copy(activeMessage = MessageReference(id, 43L, "other"))
            model.loadMessageList(outside)
            runCurrent()
            verify(loader).getMessageList(outside)
            val filtered = config.copy(search = LocalMessageSearch().apply {
                addAccountId(id)
                addAllowedFolder(42L)
                and(MessageSearchField.SUBJECT, "receipt", SearchAttribute.CONTAINS)
            }, activeMessage = MessageReference(id, 42L, "excluded"))
            model.loadMessageList(filtered)
            runCurrent()
            verify(loader).getMessageList(filtered)
        } finally {
            list.removeObserver(observer)
            runCurrent()
            Dispatchers.resetMain()
        }
    }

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
            MessageListInfo(emptyList(), false, false, true, showingThreadedList = false),
        )
        val repository = mock<MessageListRepository>()
        val subject = MessageListLiveData(loader, accountManager, repository, backgroundScope, config, dispatcher)
        val observer = Observer<MessageListLoadResult> {}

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

    @Test
    fun failedSearchRetainsLastSuccessfulRowsUntilRetryReturnsARealEmptyResult() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val accountId = AccountIdFactory.of("6b84207b-25de-4dab-97c3-953bbf03fec6")
        val account = mock<LegacyAccount>()
        whenever(account.id).thenReturn(accountId)
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.findAll()).thenReturn(listOf(account))
        val config = MessageListConfig(
            search = LocalMessageSearch().apply {
                isManualSearch = true
                addAccountId(accountId)
                and(MessageSearchField.SUBJECT, "fixture", SearchAttribute.CONTAINS)
            },
            showingThreadedList = false,
            sortType = SortType.SORT_DATE,
            sortAscending = false,
            sortDateAscending = false,
            activeMessage = null,
            sortOverrides = emptyMap(),
        )
        val reference = MessageReference(accountId, 42, "selected")
        val row = mock<MessageListItem>()
        whenever(row.messageReference).thenReturn(reference)
        whenever(row.uniqueId).thenReturn(7L)
        val repository = mock<MessageListRepository>()
        whenever(repository.getMessages<MessageListItem>(eq(accountId), any(), any(), any(), any()))
            .thenThrow(IllegalStateException("Initial query failed"))
            .thenReturn(listOf(row))
            .thenThrow(IllegalStateException("Refresh failed"))
        whenever(repository.getThreadedMessages<MessageListItem>(eq(accountId), any(), any(), any(), any()))
            .thenThrow(IllegalStateException("Grouped query failed"))
            .thenReturn(emptyList())
        val loader = MessageListLoader(accounts, mock(), repository, mock(), mock(), mock(), mock())
        val factory = mock<MessageListLiveDataFactory>()
        whenever(factory.create(any(), any())).thenAnswer { call ->
            MessageListLiveData(loader, accounts, repository, backgroundScope, call.getArgument(1), dispatcher)
        }
        val model = MessageListViewModel(factory, mock())
        val snapshots = mutableListOf<List<MessageListItem>>()
        val observer = Observer<MessageListInfo> { snapshots.add(it.messageListItems) }
        val lists = model.getMessageListLiveData()

        Dispatchers.setMain(dispatcher)
        try {
            lists.observeForever(observer)
            model.loadMessageList(config)
            runCurrent()
            assertThat(model.loadFailed.value).isEqualTo(true)
            assertThat(snapshots.size).isEqualTo(0)

            model.retryMessageList()
            runCurrent()
            assertThat(model.loadFailed.value).isEqualTo(false)
            assertThat(snapshots).isEqualTo(listOf(listOf(row)))

            val mailbox = checkNotNull(lists.value).readerMailbox
            assertThat(mailbox.page(reference)?.itemId).isEqualTo(7L)

            val listener = argumentCaptor<MessageListChangedListener>().run {
                verify(repository, times(2)).addListener(eq(accountId), capture())
                lastValue
            }
            listener.onMessageListChanged()
            runCurrent()
            assertThat(model.loadFailed.value).isEqualTo(true)
            assertThat(lists.value?.messageListItems).isEqualTo(listOf(row))
            assertThat(snapshots.size).isEqualTo(1)

            model.loadMessageList(config.copy(showingThreadedList = true))
            runCurrent()
            assertThat(model.loadFailed.value).isEqualTo(true)
            assertThat(lists.value?.showingThreadedList).isEqualTo(false)
            assertThat(lists.value?.readerMailbox === mailbox).isEqualTo(true)
            assertThat(snapshots.size).isEqualTo(1)

            model.retryMessageList()
            runCurrent()
            assertThat(model.loadFailed.value).isEqualTo(false)
            assertThat(lists.value?.showingThreadedList).isEqualTo(true)
            assertThat(lists.value?.readerMailbox?.page(reference)).isEqualTo(null)
            assertThat(snapshots).isEqualTo(listOf(listOf(row), emptyList()))
        } finally {
            lists.removeObserver(observer)
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun unknownPaginationNeedsLoadedRowsOrAPreviousSync() {
        val accountId = AccountIdFactory.create()
        val account = mock<LegacyAccount>()
        whenever(account.id).thenReturn(accountId)
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.findAll()).thenReturn(listOf(account))
        val stores = mock<LocalStoreProvider>()
        val store = mock<LocalStore>()
        val folder = mock<LocalFolder>()
        whenever(stores.getInstance(accountId)).thenReturn(store)
        whenever(store.getFolder(42L)).thenReturn(folder)
        val repository = mock<MessageListRepository>()
        val row = mock<MessageListItem>()
        whenever(row.messageReference).thenReturn(MessageReference(accountId, 42L, "on-device"))
        val config = MessageListConfig(
            LocalMessageSearch().apply { addAllowedFolder(42L) }, false, SortType.SORT_DATE, false, false, null, emptyMap(),
        )
        val loader = MessageListLoader(accounts, stores, repository, mock(), mock(), mock(), mock())
        fun offersPagination(state: MoreMessages, lastChecked: Long = 0L, rows: List<MessageListItem> = emptyList()): Boolean {
            whenever(folder.moreMessages).thenReturn(state)
            whenever(folder.lastChecked).thenReturn(lastChecked)
            whenever(repository.getMessages<MessageListItem>(eq(accountId), any(), any(), any(), any())).thenReturn(rows)
            return (loader.getMessageList(config) as MessageListInfo).hasMoreMessages
        }

        assertThat(offersPagination(MoreMessages.UNKNOWN)).isEqualTo(false)
        assertThat(offersPagination(MoreMessages.UNKNOWN, rows = listOf(row))).isEqualTo(true)
        assertThat(offersPagination(MoreMessages.UNKNOWN, lastChecked = 1L)).isEqualTo(true)
        assertThat(offersPagination(MoreMessages.TRUE)).isEqualTo(true)
        assertThat(offersPagination(MoreMessages.FALSE, lastChecked = 1L, rows = listOf(row))).isEqualTo(false)
        whenever(folder.isLocalOnly).thenReturn(true)
        assertThat(offersPagination(MoreMessages.TRUE)).isEqualTo(false)
    }

    @Test
    fun failedFolderMetadataIsRetryableButAnUnmappedUnifiedFolderIsEmpty() {
        val accountId = AccountIdFactory.create()
        val account = mock<LegacyAccount>()
        whenever(account.id).thenReturn(accountId)
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.findAll()).thenReturn(listOf(account))
        val repository = mock<MessageListRepository>()
        whenever(repository.getMessages<MessageListItem>(eq(accountId), any(), any(), any(), any()))
            .thenReturn(emptyList())
        val stores = mock<LocalStoreProvider>()
        val store = mock<LocalStore>()
        val folder = mock<LocalFolder>()
        whenever(stores.getInstance(accountId)).thenReturn(store)
        whenever(store.getFolder(42L)).thenReturn(folder)
        doThrow(MessagingException("Folder could not be opened")).doNothing().whenever(folder).open()
        val loader = MessageListLoader(accounts, stores, repository, mock(), mock(), mock(), mock())
        val config = MessageListConfig(
            LocalMessageSearch().apply { addAllowedFolder(42L) }, false, SortType.SORT_DATE, false, false, null, emptyMap(),
        )
        assertThat(loader.getMessageList(config)).isEqualTo(MessageListLoadResult.Failed)
        val recovered = loader.getMessageList(config) as MessageListInfo
        assertThat(recovered.messageListItems).isEqualTo(emptyList())
        assertThat(recovered.hasUnsyncedFolders).isEqualTo(true)

        whenever(account.archiveFolderId).thenReturn(null)
        val unified = config.copy(search = LocalMessageSearch.createUnifiedSearch(FolderRole.ARCHIVE))
        val unmapped = loader.getMessageList(unified) as MessageListInfo
        assertThat(unmapped.messageListItems).isEqualTo(emptyList())
        assertThat(unmapped.hasUnsyncedFolders).isEqualTo(false)
    }
}
