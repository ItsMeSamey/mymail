package app.smallthings.email.legacy.ui.messagelist

import android.database.sqlite.SQLiteDatabase
import androidx.lifecycle.Observer
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.compat.legacy.mailstore.MessageListChangedListener
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.feature.search.legacy.api.MessageSearchField
import app.smallthings.email.feature.search.legacy.api.SearchAttribute
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.storage.messages.createDatabase
import app.smallthings.email.legacy.storage.messages.createFolder
import app.smallthings.email.legacy.storage.messages.createLockableDatabaseMock
import assertk.assertThat
import assertk.assertions.isEqualTo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.thunderbird.components.core.logging.Logger
import org.junit.Test
import org.mockito.Answers
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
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
    fun retainedRowObjectCannotAuthorizeWorkAfterNewQueryStarts() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val id = AccountIdFactory.create()
        val account = mock<LegacyAccount>()
        whenever(account.id).thenReturn(id)
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.findAll()).thenReturn(listOf(account))
        val config = MessageListConfig(
            LocalMessageSearch().apply { addAccountId(id) }, false, SortType.SORT_DATE, false, false, null, emptyMap(),
        )
        val first = MessageListInfo(emptyList(), false, true, true, false)
        val loader = mock<MessageListLoader>()
        whenever(loader.getMessageList(any())).thenReturn(first).thenReturn(MessageListLoadResult.Failed).thenReturn(first)
        val repository = mock<MessageListRepository>()
        val factory = mock<MessageListLiveDataFactory>()
        whenever(factory.create(any(), any())).thenAnswer { call ->
            MessageListLiveData(loader, accounts, repository, backgroundScope, call.getArgument(1), dispatcher)
        }
        val model = MessageListViewModel(factory, mock())
        val lists = model.getMessageListLiveData()
        val observer = Observer<MessageListInfo> {}
        Dispatchers.setMain(dispatcher)
        try {
            lists.observeForever(observer)
            model.loadMessageList(config)
            runCurrent()
            val old = model.rowsRevision(first)
            assertThat(model.ownsRowsRevision(old)).isEqualTo(true)
            val replacement = config.copy(showingThreadedList = true)
            model.loadMessageList(replacement)
            assertThat(lists.value === first).isEqualTo(true)
            assertThat(model.ownsRowsRevision(old)).isEqualTo(false)
            assertThat(model.retryMessageList()).isEqualTo(false)
            runCurrent()
            assertThat(model.loadFailed.value).isEqualTo(true)
            assertThat(model.retryMessageList()).isEqualTo(true)
            assertThat(model.retryMessageList()).isEqualTo(false)
            runCurrent()
            val current = model.rowsRevision(first)
            assertThat(model.ownsRowsRevision(current)).isEqualTo(true)
            assertThat(current > old).isEqualTo(true)
            assertThat(model.ownsRowsRevision(old)).isEqualTo(false)
        } finally {
            lists.removeObserver(observer)
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun replacingSourceFromFailureObserverPreventsOldSuccessPublication() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val id = AccountIdFactory.create()
        val account = mock<LegacyAccount>()
        whenever(account.id).thenReturn(id)
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.findAll()).thenReturn(listOf(account))
        val original = MessageListConfig(
            LocalMessageSearch().apply { addAccountId(id) }, false, SortType.SORT_DATE, false, false, null, emptyMap(),
        )
        val replacement = original.copy(showingThreadedList = true)
        val supersededRows = MessageListInfo(emptyList(), false, true, true, false)
        val currentRows = MessageListInfo(emptyList(), false, false, true, true)
        val loader = mock<MessageListLoader>()
        whenever(loader.getMessageList(original)).thenReturn(MessageListLoadResult.Failed).thenReturn(supersededRows)
        whenever(loader.getMessageList(replacement)).thenReturn(currentRows)
        val repository = mock<MessageListRepository>()
        val factory = mock<MessageListLiveDataFactory>()
        whenever(factory.create(any(), any())).thenAnswer { call ->
            MessageListLiveData(loader, accounts, repository, backgroundScope, call.getArgument(1), dispatcher)
        }
        val model = MessageListViewModel(factory, mock())
        val rows = mutableListOf<MessageListInfo>()
        val observer = Observer<MessageListInfo> { rows.add(it) }
        var sawFailure = false
        val errorObserver = Observer<Boolean> { failed ->
            if (failed) {
                sawFailure = true
            } else if (sawFailure) {
                sawFailure = false
                model.loadMessageList(replacement)
            }
        }
        val lists = model.getMessageListLiveData()
        Dispatchers.setMain(dispatcher)
        try {
            lists.observeForever(observer)
            model.loadFailed.observeForever(errorObserver)
            model.loadMessageList(original)
            runCurrent()
            assertThat(model.retryMessageList()).isEqualTo(true)
            runCurrent()
            assertThat(rows).isEqualTo(listOf(currentRows))
            assertThat(model.rowsRevision(supersededRows)).isEqualTo(0L)
        } finally {
            lists.removeObserver(observer)
            model.loadFailed.removeObserver(errorObserver)
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun reentrantFactoryCannotInstallTheOlderQueryAfterReplacement() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val accountId = AccountIdFactory.create()
        val account = mock<LegacyAccount>()
        whenever(account.id).thenReturn(accountId)
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.findAll()).thenReturn(listOf(account))
        val original = MessageListConfig(
            LocalMessageSearch().apply { addAccountId(accountId) }, false, SortType.SORT_DATE, false, false, null, emptyMap(),
        )
        val replacement = original.copy(showingThreadedList = true)
        val rows = MessageListInfo(emptyList(), false, false, true, true)
        val loader = mock<MessageListLoader>()
        whenever(loader.getMessageList(replacement)).thenReturn(rows)
        val repository = mock<MessageListRepository>()
        val factory = mock<MessageListLiveDataFactory>()
        val model = MessageListViewModel(factory, mock())
        whenever(factory.create(any(), eq(original))).thenAnswer {
            model.loadMessageList(replacement)
            MessageListLiveData(loader, accounts, repository, backgroundScope, original, dispatcher)
        }
        whenever(factory.create(any(), eq(replacement))).thenAnswer {
            MessageListLiveData(loader, accounts, repository, backgroundScope, replacement, dispatcher)
        }
        val lists = model.getMessageListLiveData()
        val observer = Observer<MessageListInfo> {}
        Dispatchers.setMain(dispatcher)
        try {
            lists.observeForever(observer)
            model.loadMessageList(original)
            runCurrent()
            verify(loader, never()).getMessageList(original)
            verify(loader).getMessageList(replacement)
            assertThat(lists.value).isEqualTo(rows)
            assertThat(model.ownsRowsRevision(model.rowsRevision(rows))).isEqualTo(true)
        } finally {
            lists.removeObserver(observer)
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun detachingDuringRegistrationOnlyReloadsTheReplacementActivation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val id = AccountIdFactory.create()
        val account = mock<LegacyAccount>()
        whenever(account.id).thenReturn(id)
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.findAll()).thenReturn(listOf(account))
        val config = MessageListConfig(
            LocalMessageSearch().apply { addAccountId(id) }, false, SortType.SORT_DATE, false, false, null, emptyMap(),
        )
        val repository = mock<MessageListRepository>()
        val loader = mock<MessageListLoader>()
        val rows = MessageListInfo(emptyList(), false, false, true, false)
        whenever(loader.getMessageList(config)).thenReturn(rows)
        val source = MessageListLiveData(loader, accounts, repository, backgroundScope, config, dispatcher)
        val observer = Observer<MessageListLoadResult> {}
        var registered = 0
        doAnswer {
            if (++registered == 1) {
                source.removeObserver(observer)
                source.observeForever(observer)
            }
            null
        }.whenever(repository).addListener(eq(id), any())

        Dispatchers.setMain(dispatcher)
        try {
            source.observeForever(observer)
            runCurrent()
            verify(loader).getMessageList(config)
            val listeners = argumentCaptor<MessageListChangedListener>()
            verify(repository, times(2)).addListener(eq(id), listeners.capture())
            verify(repository).removeListener(listeners.firstValue)
            assertThat(source.value).isEqualTo(rows)
            source.removeObserver(observer)
            runCurrent()
            verify(repository).removeListener(listeners.lastValue)
        } finally {
            source.removeObserver(observer)
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun retryLoggerCannotSupersedeTheQueryItReentersToInstall() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val id = AccountIdFactory.create()
        val account = mock<LegacyAccount>()
        whenever(account.id).thenReturn(id)
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.findAll()).thenReturn(listOf(account))
        val original = MessageListConfig(
            LocalMessageSearch().apply { addAccountId(id) }, false, SortType.SORT_DATE, false, false, null, emptyMap(),
        )
        val replacement = original.copy(showingThreadedList = true)
        val rows = MessageListInfo(emptyList(), false, false, true, true)
        val loader = mock<MessageListLoader>()
        whenever(loader.getMessageList(original)).thenReturn(MessageListLoadResult.Failed)
        whenever(loader.getMessageList(replacement)).thenReturn(rows)
        val factory = mock<MessageListLiveDataFactory>()
        val repository = mock<MessageListRepository>()
        whenever(factory.create(any(), any())).thenAnswer { call ->
            MessageListLiveData(loader, accounts, repository, backgroundScope, call.getArgument(1), dispatcher)
        }
        var onNextLog: (() -> Unit)? = null
        val logger = mock<Logger>(defaultAnswer = { invocation ->
            val action = onNextLog
            onNextLog = null
            action?.invoke()
            Answers.RETURNS_DEFAULTS.answer(invocation)
        })
        val model = MessageListViewModel(factory, logger)
        val lists = model.getMessageListLiveData()
        val observer = Observer<MessageListInfo> {}
        Dispatchers.setMain(dispatcher)
        try {
            lists.observeForever(observer)
            model.loadMessageList(original)
            runCurrent()
            assertThat(model.loadFailed.value).isEqualTo(true)

            onNextLog = { model.loadMessageList(replacement) }
            assertThat(model.retryMessageList()).isEqualTo(false)
            runCurrent()
            verify(loader).getMessageList(original)
            verify(loader).getMessageList(replacement)
            assertThat(lists.value).isEqualTo(rows)
            assertThat(model.ownsRowsRevision(model.rowsRevision(rows))).isEqualTo(true)
        } finally {
            lists.removeObserver(observer)
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun cancelledRegistrationCannotPublishFailureWhileTheObserverStaysAttached() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]))
        val id = AccountIdFactory.create()
        val account = mock<LegacyAccount>()
        whenever(account.id).thenReturn(id)
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.findAll()).thenReturn(listOf(account))
        val config = MessageListConfig(
            LocalMessageSearch().apply { addAccountId(id) }, false, SortType.SORT_DATE, false, false, null, emptyMap(),
        )
        val repository = mock<MessageListRepository>()
        doAnswer {
            scope.cancel()
            error("Registration failed after scope cancellation")
        }.whenever(repository).addListener(eq(id), any())
        val loader = mock<MessageListLoader>()
        val source = MessageListLiveData(loader, accounts, repository, scope, config, dispatcher)
        val delivered = mutableListOf<MessageListLoadResult>()
        val observer = Observer<MessageListLoadResult> { delivered.add(it) }

        Dispatchers.setMain(dispatcher)
        try {
            source.observeForever(observer)
            runCurrent()
            val listener = argumentCaptor<MessageListChangedListener>()
            verify(repository).addListener(eq(id), listener.capture())
            verify(repository).removeListener(listener.firstValue)
            verify(loader, never()).getMessageList(config)
            assertThat(delivered.size).isEqualTo(0)
        } finally {
            source.removeObserver(observer)
            scope.cancel()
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
        val expectedAccount = accountId
        whenever(repository.getMessageRows<MessageListItem>(argThat { this.accountId == expectedAccount && !grouped }, any()))
            .thenThrow(IllegalStateException("Initial query failed"))
            .thenReturn(listOf(row))
            .thenThrow(IllegalStateException("Refresh failed"))
        whenever(repository.getMessageRows<MessageListItem>(argThat { this.accountId == expectedAccount && grouped }, any()))
            .thenThrow(IllegalStateException("Grouped query failed"))
            .thenReturn(emptyList())
        val loader = MessageListLoader(accounts, mock(), repository, mock(), mock(), mock())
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

            val goodRows = checkNotNull(lists.value)
            val goodRevision = model.rowsRevision(goodRows)
            val mailbox = goodRows.readerMailbox
            assertThat(mailbox.page(reference)?.itemId).isEqualTo(7L)

            val listener = argumentCaptor<MessageListChangedListener>().run {
                verify(repository, times(2)).addListener(eq(accountId), capture())
                lastValue
            }
            listener.onMessageListChanged()
            runCurrent()
            assertThat(model.loadFailed.value).isEqualTo(true)
            assertThat(model.ownsRowsRevision(goodRevision)).isEqualTo(false)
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
    fun unknownPaginationNeedsLoadedRowsOrAPreviousSync() = withFolderDatabase { database ->
        val accountId = AccountIdFactory.create()
        val account = mock<LegacyAccount>()
        whenever(account.id).thenReturn(accountId)
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.findAll()).thenReturn(listOf(account))
        val stores = folderStore(accountId, database)
        val folderId = database.createFolder(isLocalOnly = false)
        val repository = mock<MessageListRepository>()
        val row = mock<MessageListItem>()
        whenever(row.messageReference).thenReturn(MessageReference(accountId, folderId, "on-device"))
        val config = MessageListConfig(
            LocalMessageSearch().apply { addAllowedFolder(folderId) }, false, SortType.SORT_DATE, false, false, null, emptyMap(),
        )
        val loader = MessageListLoader(accounts, stores, repository, mock(), mock(), mock())
        val expectedAccount = accountId
        fun offersPagination(state: MoreMessages, lastChecked: Long? = null, rows: List<MessageListItem> = emptyList()): Boolean {
            database.execSQL("UPDATE folders SET more_messages=?,last_updated=? WHERE id=?",
                arrayOf(state.databaseName, lastChecked, folderId))
            whenever(repository.getMessageRows<MessageListItem>(argThat { this.accountId == expectedAccount && !grouped }, any()))
                .thenReturn(rows)
            return (loader.getMessageList(config) as MessageListInfo).hasMoreMessages
        }

        assertThat(offersPagination(MoreMessages.UNKNOWN)).isEqualTo(false)
        assertThat(offersPagination(MoreMessages.UNKNOWN, rows = listOf(row))).isEqualTo(true)
        assertThat(offersPagination(MoreMessages.UNKNOWN, lastChecked = 1L)).isEqualTo(true)
        assertThat(offersPagination(MoreMessages.TRUE)).isEqualTo(true)
        assertThat(offersPagination(MoreMessages.FALSE, lastChecked = 1L, rows = listOf(row))).isEqualTo(false)
        database.execSQL("UPDATE folders SET local_only=1 WHERE id=?", arrayOf(folderId))
        assertThat(offersPagination(MoreMessages.TRUE)).isEqualTo(false)
    }

    @Test
    fun failedFolderMetadataIsRetryableButAnUnmappedUnifiedFolderIsEmpty() = withFolderDatabase { database ->
        val accountId = AccountIdFactory.create()
        val account = mock<LegacyAccount>()
        whenever(account.id).thenReturn(accountId)
        val accounts = mock<LegacyAccountManager>()
        whenever(accounts.findAll()).thenReturn(listOf(account))
        val repository = mock<MessageListRepository>()
        val expectedAccount = accountId
        whenever(repository.getMessageRows<MessageListItem>(argThat { this.accountId == expectedAccount && !grouped }, any()))
            .thenReturn(emptyList())
        val stores = folderStore(accountId, database)
        val loader = MessageListLoader(accounts, stores, repository, mock(), mock(), mock())
        val folderId = 42L
        val config = MessageListConfig(
            LocalMessageSearch().apply { addAllowedFolder(folderId) }, false, SortType.SORT_DATE, false, false, null, emptyMap(),
        )
        assertThat(loader.getMessageList(config)).isEqualTo(MessageListLoadResult.Failed)
        database.execSQL("INSERT INTO folders (id,name,type,local_only) VALUES (?,?,?,?)",
            arrayOf(folderId, "Inbox fixture", "inbox", 0))
        val recovered = loader.getMessageList(config) as MessageListInfo
        assertThat(recovered.messageListItems).isEqualTo(emptyList())
        assertThat(recovered.hasUnsyncedFolders).isEqualTo(true)
        assertThat(recovered.remoteFolderTargets).isEqualTo(mapOf(accountId to folderId))

        whenever(account.archiveFolderId).thenReturn(null)
        val unified = config.copy(search = LocalMessageSearch.createUnifiedSearch(FolderRole.ARCHIVE))
        val unmapped = loader.getMessageList(unified) as MessageListInfo
        assertThat(unmapped.messageListItems).isEqualTo(emptyList())
        assertThat(unmapped.hasUnsyncedFolders).isEqualTo(false)
        assertThat(unmapped.remoteFolderTargets).isEqualTo(emptyMap())
        verify(stores, times(2)).getInstance(accountId)
    }

    private fun folderStore(accountId: AccountId, database: SQLiteDatabase): LocalStoreProvider {
        val store = mock<LocalStore>()
        whenever(store.accountId).thenReturn(accountId)
        whenever(store.database).thenReturn(createLockableDatabaseMock(database))
        return mock<LocalStoreProvider>().also { whenever(it.getInstance(accountId)).thenReturn(store) }
    }

    private fun withFolderDatabase(block: (SQLiteDatabase) -> Unit) {
        val database = createDatabase()
        try {
            block(database)
        } finally {
            database.close()
        }
    }
}
