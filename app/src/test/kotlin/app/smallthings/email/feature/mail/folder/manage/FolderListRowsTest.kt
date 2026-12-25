package app.smallthings.email.legacy.ui.managefolders

import android.app.Application
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.Observer
import androidx.preference.CheckBoxPreference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceManager
import app.smallthings.email.compat.legacy.mailstore.FolderSettingsChangedListener
import app.smallthings.email.compat.legacy.mailstore.ListenableMessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderType
import app.smallthings.email.feature.mail.folder.api.Folder
import app.smallthings.email.feature.mail.folder.api.FolderDetails
import app.smallthings.email.feature.mail.folder.api.data.FolderError
import app.smallthings.email.feature.mail.folder.api.data.repository.FolderDetailsRepository
import app.smallthings.email.feature.mail.folder.api.data.repository.PartialUpdatableFolderDetails
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.logging.Log
import assertk.assertThat
import assertk.assertions.isEqualTo
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

class FolderListRowsTest {
    private val inbox = FolderListItem(3L, 0, "Inbox")
    private val receipts = FolderListItem(4L, 0, "Receipts")
    private val archive = FolderListItem(5L, 0, "Archive")

    @Test
    fun filterKeepsFolderOrderAndUsesCaseInsensitiveAlternativeTerms() {
        val rows = filterFolderRows(listOf(inbox, receipts, archive), "ARK  ARCH INB", Locale.ROOT)

        assertEquals(listOf(inbox.copy(first = true), archive.copy(last = true)), rows)
    }

    @Test
    fun roleLabelsAreSearchableEvenWhenOneDuplicatesThePhysicalName() {
        val alias = FolderListItem(9L, 0, "Deleted Items", roles = listOf("Archive", "Trash"))
        val sameName = FolderListItem(10L, 0, "Sent", roles = listOf("Sent"))
        assertEquals(null, sameName.roleDetail(Locale.ROOT))
        val results = filterFolderRows(listOf(alias, sameName), "trash", Locale.ROOT)
        assertEquals(listOf(9L), results.map { it.folderId })
        assertEquals("Deleted Items", results.single().displayName)
    }

    @Test
    fun visibleRowsGetNewPanelEdgesAfterFilterAndFolderRefresh() {
        val folders = listOf(inbox, receipts, archive)
        assertEquals(
            listOf(inbox.copy(first = true), receipts, archive.copy(last = true)),
            filterFolderRows(folders, "", Locale.ROOT),
        )
        assertEquals(
            listOf(receipts.copy(first = true, last = true)),
            filterFolderRows(folders, "receipts", Locale.ROOT),
        )
        assertTrue(filterFolderRows(listOf(inbox, archive), "receipts", Locale.ROOT).isEmpty())
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FolderSettingsDataStoreTest {
    @Before
    fun setUpLogger() {
        Log.logger = TestLogger()
    }

    private val accountId = AccountIdFactory.of("00000000-0000-4000-8000-000000000001")
    private val stores = mock<MessageStoreManager>()
    private val folderStore = mock<ListenableMessageStore>()
    private val folderId = 42L
    private val initial = FolderDetails(
        folder = Folder(folderId, "Test Folder", FolderType.REGULAR, isLocalOnly = false),
        isInTopGroup = false,
        isSyncEnabled = false,
        isVisible = true,
        isNotificationsEnabled = false,
        isPushEnabled = false,
    )

    @Test
    fun `clear confirmation dispatches only for the loaded regular folder and account`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val controller = mock<MessagingController>()
            val vm = FolderSettingsViewModel(writer(Repository(initial)), controller)
            vm.onClearFolderConfirmation(accountId, folderId)
            verifyNoInteractions(controller)

            val data = vm.getFolderSettingsLiveData(accountId, folderId)
            val observer = Observer<FolderSettingsResult> {}
            data.observeForever(observer)
            try {
                advanceUntilIdle()
                assertThat(vm.showClearFolderInMenu).isEqualTo(true)
                vm.onClearFolderConfirmation(AccountIdFactory.create(), folderId)
                vm.onClearFolderConfirmation(accountId, folderId + 1)
                verifyNoInteractions(controller)
                vm.onClearFolderConfirmation(accountId, folderId)
                verify(controller).clearFolder(accountId, folderId)
                verifyNoMoreInteractions(controller)
            } finally {
                data.removeObserver(observer)
                advanceUntilIdle()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `open screen refreshes in place and resumes from a fresh snapshot without leaking its listener`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val repo = Repository(initial)
            val vm = FolderSettingsViewModel(writer(repo), mock())
            val live = vm.getFolderSettingsLiveData(accountId, folderId)
            val states = mutableListOf<FolderSettingsResult>()
            val view = Observer<FolderSettingsResult> { states.add(it) }
            live.observeForever(view)
            try {
                advanceUntilIdle()
                val store = (states.single() as FolderSettingsData).dataStore
                val events = argumentCaptor<FolderSettingsChangedListener>()
                verify(folderStore).addFolderSettingsChangedListener(events.capture())
                repo.stored = initial.copy(isSyncEnabled = true)
                events.firstValue.onFolderSettingsChanged()
                advanceUntilIdle()
                assertThat(store.getBoolean(KEY_SYNC, false)).isEqualTo(true)
                assertThat(states.size).isEqualTo(1)
                assertThat(repo.writes.size).isEqualTo(0)

                live.removeObserver(view)
                advanceUntilIdle()
                verify(folderStore).removeFolderSettingsChangedListener(events.firstValue)
                repo.stored = initial.copy(isVisible = false)
                events.firstValue.onFolderSettingsChanged()
                advanceUntilIdle()
                assertThat(store.getBoolean(KEY_VISIBLE, false)).isEqualTo(true)
                live.observeForever(view)
                advanceUntilIdle()
                verify(folderStore, times(2)).addFolderSettingsChangedListener(events.capture())
                assertThat((states.last() as FolderSettingsData).dataStore === store).isEqualTo(true)
                assertThat(store.getBoolean(KEY_VISIBLE, true)).isEqualTo(false)
                repo.stored = null
                events.lastValue.onFolderSettingsChanged()
                advanceUntilIdle()
                assertThat(states.last()).isEqualTo(FolderNotFound)
                assertThat(vm.showClearFolderInMenu).isEqualTo(false)
            } finally {
                live.removeObserver(view)
                advanceUntilIdle()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `transient first lookup recovers without another notification`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val repo = Repository(initial).apply { failNextRead = true }
            val live = FolderSettingsViewModel(writer(repo), mock()).getFolderSettingsLiveData(accountId, folderId)
            val view = Observer<FolderSettingsResult> {}
            live.observeForever(view)
            try {
                runCurrent()
                verify(folderStore).addFolderSettingsChangedListener(org.mockito.kotlin.any())
                assertThat(live.value).isEqualTo(null)
                advanceTimeBy(1_000L)
                runCurrent()
                val store = (live.value as FolderSettingsData).dataStore
                assertThat(store.getBoolean(KEY_VISIBLE, false)).isEqualTo(true)
                assertThat(repo.writes.size).isEqualTo(0)
            } finally {
                live.removeObserver(view)
                runCurrent()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `initial listener failure still displays the snapshot and retries while observed`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val repo = Repository(initial)
            val live = FolderSettingsViewModel(writer(repo), mock()).getFolderSettingsLiveData(accountId, folderId)
            whenever(stores.getMessageStore(accountId)).thenThrow(IllegalStateException()).thenReturn(folderStore)
            val view = Observer<FolderSettingsResult> {}
            live.observeForever(view)
            val events = argumentCaptor<FolderSettingsChangedListener>()
            try {
                runCurrent()
                val store = (live.value as FolderSettingsData).dataStore
                verifyNoInteractions(folderStore)
                advanceTimeBy(1_000L)
                runCurrent()
                verify(folderStore).addFolderSettingsChangedListener(events.capture())
                repo.stored = initial.copy(isSyncEnabled = true)
                events.firstValue.onFolderSettingsChanged()
                runCurrent()
                assertThat(store.getBoolean(KEY_SYNC, false)).isEqualTo(true)
                assertThat(repo.writes.size).isEqualTo(0)
            } finally {
                live.removeObserver(view)
                runCurrent()
            }
            verify(folderStore).removeFolderSettingsChangedListener(events.firstValue)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `external update while a partial save is pending preserves the pending value and rebinds other fields`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val finish = CompletableDeferred<Unit>()
        try {
            val repo = Repository(initial)
            val started = CompletableDeferred<Unit>()
            repo.beforeWrite = { started.complete(Unit); finish.await() }
            val live = FolderSettingsViewModel(writer(repo), mock()).getFolderSettingsLiveData(accountId, folderId)
            val view = Observer<FolderSettingsResult> {}
            live.observeForever(view)
            try {
                advanceUntilIdle()
                val store = (live.value as FolderSettingsData).dataStore
                val events = argumentCaptor<FolderSettingsChangedListener>()
                verify(folderStore).addFolderSettingsChangedListener(events.capture())
                store.putBoolean(KEY_SYNC, true)
                started.await()
                repo.stored = initial.copy(isVisible = false)
                events.firstValue.onFolderSettingsChanged()
                assertThat(store.getBoolean(KEY_SYNC, false)).isEqualTo(true)
                finish.complete(Unit)
                advanceUntilIdle()
                assertThat(store.getBoolean(KEY_VISIBLE, true)).isEqualTo(false)
                assertThat(store.getBoolean(KEY_SYNC, false)).isEqualTo(true)
                assertThat(store.updates.value).isEqualTo(Unit)
                assertThat(repo.writes).isEqualTo(listOf(PartialUpdatableFolderDetails(folderId, syncEnabled = true)))
            } finally {
                finish.complete(Unit)
                live.removeObserver(view)
                advanceUntilIdle()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `clear local messages is unavailable for the delivery queue or a missing folder`() {
        assertThat(initial.folder.canClearLocalMessages()).isEqualTo(true)
        assertThat(initial.folder.copy(type = FolderType.OUTBOX).canClearLocalMessages()).isEqualTo(false)
        assertThat(initial.folder.copy(id = 0L).canClearLocalMessages()).isEqualTo(false)
    }

    @Test
    fun `rapid changes persist in admission order without rewriting other fields`() = runTest {
        val repo = Repository(initial)
        val firstWriteStarted = CompletableDeferred<Unit>()
        val finishFirstWrite = CompletableDeferred<Unit>()
        repo.beforeWrite = {
            if (repo.writes.size == 1) {
                firstWriteStarted.complete(Unit)
                finishFirstWrite.await()
            }
        }
        val writer = writer(repo)
        val store = FolderSettingsDataStore(writer, accountId, initial)

        store.putBoolean(KEY_SYNC, true)
        firstWriteStarted.await()
        store.putBoolean(KEY_VISIBLE, false)
        store.putBoolean(KEY_SYNC, false)
        assertThat(store.getBoolean(KEY_SYNC, true)).isEqualTo(false)
        assertThat(store.getBoolean(KEY_VISIBLE, true)).isEqualTo(false)
        assertThat(repo.writes.size).isEqualTo(1)

        finishFirstWrite.complete(Unit)
        advanceUntilIdle()

        assertThat(repo.writes).isEqualTo(
            listOf(
                PartialUpdatableFolderDetails(folderId, syncEnabled = true),
                PartialUpdatableFolderDetails(folderId, visible = false),
                PartialUpdatableFolderDetails(folderId, syncEnabled = false),
            ),
        )
        assertThat(repo.stored).isEqualTo(initial.copy(isVisible = false))
    }

    @Test
    fun `a failed write reverts the field and later writes can succeed`() = runTest {
        val repo = Repository(initial)
        val writer = writer(repo)
        val store = FolderSettingsDataStore(writer, accountId, initial)
        repo.beforeWrite = { if (repo.writes.size == 1) error("Test storage failure") }

        store.putBoolean(KEY_SYNC, true)
        advanceUntilIdle()

        assertThat(store.getBoolean(KEY_SYNC, true)).isEqualTo(false)
        assertThat(store.saveFailures.value).isEqualTo(Unit)
        store.putBoolean(KEY_SYNC, true)
        advanceUntilIdle()
        assertThat(repo.stored?.isSyncEnabled).isEqualTo(true)
        assertThat(store.getBoolean(KEY_SYNC, false)).isEqualTo(true)
    }

    @Test
    fun `an earlier failed write cannot undo a newer selection for the same field`() = runTest {
        val repo = Repository(initial)
        val writer = writer(repo)
        val store = FolderSettingsDataStore(writer, accountId, initial)
        repo.beforeWrite = { if (repo.writes.size == 1) error("Test storage failure") }

        store.putBoolean(KEY_SYNC, true)
        store.putBoolean(KEY_SYNC, false)
        store.putBoolean(KEY_SYNC, true)
        advanceUntilIdle()

        assertThat(store.updates.value).isEqualTo(null)
        assertThat(repo.stored?.isSyncEnabled).isEqualTo(true)
        assertThat(store.getBoolean(KEY_SYNC, false)).isEqualTo(true)
    }

    @Test
    fun `reopening settings waits for a write accepted on the previous screen`() = runTest {
        val repo = Repository(initial)
        val firstWriteStarted = CompletableDeferred<Unit>()
        val finishFirstWrite = CompletableDeferred<Unit>()
        repo.beforeWrite = {
            firstWriteStarted.complete(Unit)
            finishFirstWrite.await()
        }
        val writer = writer(repo)
        FolderSettingsDataStore(writer, accountId, initial).putBoolean(KEY_VISIBLE, false)

        val reopened = async { writer.load(accountId, folderId) }
        firstWriteStarted.await()
        assertThat(reopened.isCompleted).isEqualTo(false)
        finishFirstWrite.complete(Unit)

        assertThat(reopened.await()?.isVisible).isEqualTo(false)
    }

    @Test
    fun `deleted folders and removed accounts do not report a successful save`() = runTest {
        val repo = Repository(initial)
        val writer = writer(repo)
        val store = FolderSettingsDataStore(writer, accountId, initial)

        repo.stored = null
        store.putBoolean(KEY_VISIBLE, false)
        advanceUntilIdle()
        assertThat(store.saveFailures.value).isEqualTo(Unit)
        assertThat(writer.load(accountId, folderId)).isEqualTo(null)

        repo.removedAccount = true
        store.putBoolean(KEY_SYNC, true)
        advanceUntilIdle()
        assertThat(store.saveFailures.value).isEqualTo(Unit)
        assertThat(writer.load(accountId, folderId)).isEqualTo(null)
    }

    @Test
    fun `resume rebinds both distinct failed toggles after their completion events coalesce`() = runTest {
        val repo = Repository(initial).apply { beforeWrite = { error("Test storage failure") } }
        val store = FolderSettingsDataStore(writer(repo), accountId, initial)
        val context = RuntimeEnvironment.getApplication()
        val screen = PreferenceManager(context).createPreferenceScreen(context)
        val category = PreferenceCategory(context)
        screen.addPreference(category)
        val sync = CheckBoxPreference(context).apply {
            key = KEY_SYNC
            isPersistent = false
        }
        val visible = CheckBoxPreference(context).apply {
            key = KEY_VISIBLE
            isPersistent = false
            isChecked = true
        }
        category.addPreference(sync)
        category.addPreference(visible)
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        owner.lifecycle.currentState = Lifecycle.State.STARTED
        var rebinds = 0
        var notices = 0
        store.updates.observe(owner) {
            rebinds++
            rebindFolderSettingValues(category, store)
        }
        store.saveFailures.observe(owner) { notices++ }
        owner.lifecycle.currentState = Lifecycle.State.CREATED

        sync.isChecked = true
        visible.isChecked = false
        store.putBoolean(KEY_SYNC, true)
        store.putBoolean(KEY_VISIBLE, false)
        advanceUntilIdle()

        assertThat(rebinds).isEqualTo(0)
        assertThat(notices).isEqualTo(0)
        assertThat(sync.isChecked).isEqualTo(true)
        assertThat(visible.isChecked).isEqualTo(false)
        owner.lifecycle.currentState = Lifecycle.State.STARTED

        assertThat(rebinds).isEqualTo(1)
        assertThat(notices).isEqualTo(1)
        assertThat(sync.isChecked).isEqualTo(false)
        assertThat(visible.isChecked).isEqualTo(true)
        assertThat(repo.writes.size).isEqualTo(2)
        owner.lifecycle.currentState = Lifecycle.State.DESTROYED
    }

    private fun TestScope.writer(repository: FolderDetailsRepository): FolderSettingsWriter {
        val dispatcher = StandardTestDispatcher(testScheduler)
        whenever(stores.getMessageStore(accountId)).thenReturn(folderStore)
        return FolderSettingsWriter(repository, this, stores, ioDispatcher = dispatcher, mainDispatcher = dispatcher)
    }

    private class Repository(var stored: FolderDetails?) : FolderDetailsRepository {
        val writes = mutableListOf<PartialUpdatableFolderDetails>()
        var beforeWrite: suspend () -> Unit = {}
        var removedAccount = false
        var failNextRead = false

        override suspend fun findById(
            accountId: AccountId,
            folderId: Long,
        ): Outcome<FolderDetails?, FolderError> = if (failNextRead) {
            failNextRead = false
            Outcome.failure(FolderError.Unavailable)
        } else if (removedAccount) {
            Outcome.failure(FolderError.AccountNotFound(IllegalStateException()))
        } else {
            Outcome.success(stored)
        }

        override suspend fun update(
            accountId: AccountId,
            folderDetails: FolderDetails,
        ): Outcome<Unit, FolderError> = error("Must not overwrite the full folder")

        override suspend fun update(
            accountId: AccountId,
            partialUpdate: PartialUpdatableFolderDetails,
        ): Outcome<Unit, FolderError> {
            writes += partialUpdate
            beforeWrite()
            if (removedAccount) return Outcome.failure(FolderError.AccountNotFound(IllegalStateException()))

            stored = stored?.let { current ->
                current.copy(
                    isInTopGroup = partialUpdate.inTopGroup ?: current.isInTopGroup,
                    isSyncEnabled = partialUpdate.syncEnabled ?: current.isSyncEnabled,
                    isVisible = partialUpdate.visible ?: current.isVisible,
                    isNotificationsEnabled = partialUpdate.notificationsEnabled ?: current.isNotificationsEnabled,
                    isPushEnabled = partialUpdate.isPushEnabled ?: current.isPushEnabled,
                )
            }
            return Outcome.success(Unit)
        }
    }

    private companion object {
        const val KEY_SYNC = "folder_settings_sync"
        const val KEY_VISIBLE = "folder_settings_visible"
    }
}
