package app.smallthings.email.legacy.ui.messagelist

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.os.Parcel
import androidx.lifecycle.Observer
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.compat.legacy.mailstore.MessageListChangedListener
import app.smallthings.email.compat.legacy.mailstore.MessageListRepository
import app.smallthings.email.compat.legacy.mailstore.MoreMessages
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.account.SortType
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.preference.GeneralSettings
import app.smallthings.email.core.preference.GeneralSettingsManager
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mail.folder.FolderRole
import app.smallthings.email.feature.search.legacy.LocalMessageSearch
import app.smallthings.email.feature.search.legacy.api.MessageSearchField
import app.smallthings.email.feature.search.legacy.api.SearchAttribute
import app.smallthings.email.legacy.controller.MessagingControllerWrapper
import app.smallthings.email.legacy.mailstore.LocalStore
import app.smallthings.email.legacy.mailstore.LocalStoreProvider
import app.smallthings.email.legacy.storage.messages.createDatabase
import app.smallthings.email.legacy.storage.messages.createFolder
import app.smallthings.email.legacy.storage.messages.createLockableDatabaseMock
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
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
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext.startKoin
import org.koin.core.context.GlobalContext.stopKoin
import org.koin.dsl.module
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
import org.robolectric.RobolectricTestRunner

class FolderProjectionPreparationTest {
    @Test fun visibleRowsLeadBoundedHeadAndTailWithoutDuplicatePositions() {
        assertThat(folderProjectionPositions(10000, listOf(901, 900, 899)))
            .isEqualTo(listOf(901, 900, 0, 1, 2, 3, 4, 5, 6, 7, 9998, 9999))
        assertThat(folderProjectionPositions(3, listOf(-1, 0, 0, 1))).isEqualTo(listOf(0, 1, 2))
        assertThat(folderProjectionPositions(0, listOf(3))).isEqualTo(emptyList<Int>())
    }

    @Test fun previouslyUnavailableCompletedRowIsRetriedWhenItsLocalBodyAppears() {
        val rows = listOf("unavailable", "updated", "removed", "stable", "still missing", "new")
        val previous = mapOf("updated" to "old", "removed" to "old", "stable" to "same")
        val current = mapOf("new" to "first", "unavailable" to "first", "updated" to "new", "stable" to "same")
        val completed = rows.projectionMask { it != "new" }
        val inspection = InboxLoading.projectionInspectV1(completed, completed, rows.projectionMask { it in current },
            rows.projectionMask { previous[it] != current[it] }, false, false)
        val revised = (inspection ushr 24).toInt() and 0xfff
        assertThat(rows.filterIndexed { index, _ -> revised and (1 shl index) != 0 })
            .isEqualTo(listOf("unavailable", "updated", "removed"))
        assertThat(inspection.toInt() and 0xfff).isEqualTo(0b101000)
        assertThat(InboxLoading.projectionRefreshV1(completed, revised, 0)).isEqualTo(0b011000)
    }

    @Test fun duplicateInvalidationAndQuotaChangesDoNotTurnIntoARefillLoop() {
        val written = 1 or (1 shl 12)
        assertThat(InboxLoading.projectionBindV1(written, 1, 1L, true, true, false, true)).isEqualTo(-1)
        assertThat(InboxLoading.projectionBindV1(written, 1, 1L, true, false, false, true)).isEqualTo(0)
        val carried = InboxLoading.projectionBindV1(written, 2, 0x10L, false, true, false, false)
        assertThat(carried).isEqualTo(written shl 1)
        val scan = InboxLoading.projectionInspectV1(carried, carried, 3, 0, true, true)
        assertThat((scan ushr 12).toInt() and 0xfff).isEqualTo(2)
        assertThat(InboxLoading.projectionRefreshV1(carried, 0, 2)).isEqualTo(0)
        val unchanged = InboxLoading.projectionInspectV1(carried, carried, 3, 0, false, false)
        assertThat(unchanged).isEqualTo(3L)
    }

    @Test fun newMailDisplacesTheLastHeadRowAndKeepsTheTail() {
        val original = (0 until 40).toList()
        fun ids(rows: List<Int>) = folderProjectionPositions(rows.size, emptyList()).map(rows::get)
        val before = ids(original)
        val after = ids(listOf(100) + original)
        assertThat(before - after.toSet()).isEqualTo(listOf(7))
        assertThat(after - before.toSet()).isEqualTo(listOf(100))
        assertThat(after.takeLast(2)).isEqualTo(listOf(38, 39))
    }
}

@RunWith(RobolectricTestRunner::class)
class InboxPendingActionsRecreationTest {
    private val row = MessageReference(AccountIdFactory.create(), 1L shl 45, "opaque-uid")
    private val ids = longArrayOf(1L shl 50)
    private val epochs = longArrayOf(7L)
    private val kind = InboxPendingActions.Kind.DELETE
    private val confirm = InboxPendingActions.Channel.Positive

    @Test
    fun restoredConfirmationConsumesOnlyMatchingRequestWithOriginalRowAndEpoch() {
        val prior = InboxPendingActions()
        val targets = InboxPendingActions.Targets(listOf(row), true, InboxPendingActions.DeleteRows(ids, epochs))
        val old = prior.issue(kind, targets)
        val current = prior.issue(kind, targets)
        val restored = InboxPendingActions().also { it.restore(parcelCopy(Bundle().also(prior::save))) }

        assertNull(restored.consume(kind, old, confirm))
        val result = checkNotNull(restored.consume(kind, current, confirm))
        assertEquals(InboxPendingActions.Outcome.Delete, result.outcome)
        val admitted = result.request.targets
        assertEquals(listOf(row), admitted.messages)
        assertEquals(true, admitted.threaded)
        assertContentEquals(ids, admitted.deleteRows?.ids)
        assertContentEquals(epochs, admitted.deleteRows?.epochs)
        assertNull(restored.consume(kind, current, confirm))
    }

    @Test
    fun tokenlessLegacyDeleteCannotBeRestoredButExplicitOldPickerCanBeCanceled() {
        val targets = Bundle().apply {
            putStringArray("activeMessages", arrayOf(row.toIdentityString()))
            putLongArray("deleteRowIds", ids)
            putLongArray("deleteUidValidities", epochs)
        }
        val restored = InboxPendingActions()
        restored.restore(parcelCopy(targets))
        assertNull(restored.currentRequest())

        targets.putString("activeFolderOperation", "MOVE")
        targets.putString("activeFolderRequestId", "original-picker")
        restored.restore(parcelCopy(targets))
        assertNull(restored.consume(kind, "original-picker", confirm))
        val move = InboxPendingActions.Kind.MOVE
        val picker = InboxPendingActions.Channel.Picker
        assertEquals(InboxPendingActions.Outcome.Consume, restored.consume(move, "original-picker", picker)?.outcome)
        assertNull(restored.consume(move, "original-picker", picker, 5L))
    }

    private fun parcelCopy(bundle: Bundle): Bundle {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeBundle(bundle)
            parcel.setDataPosition(0)
            checkNotNull(parcel.readBundle(javaClass.classLoader))
        } finally {
            parcel.recycle()
        }
    }
}

class InboxRemoteSearchTest : RobolectricTest() {
    @Test
    fun rejectedSubmissionLeavesTheSamePageAvailable() {
        val model = InboxRemoteSearch()
        assertThat(model.begin()).isTrue()
        assertThat(model.finish(5)).isTrue()
        val rejected = requireNotNull(model.previewPage(5, 2))
        assertThat(rejected.start to rejected.end).isEqualTo(0 to 2)
        assertThat(model.position).isEqualTo(0)
        assertThat(model.hasMore).isTrue()

        val retried = requireNotNull(model.previewPage(5, 2))
        assertThat(retried.start to retried.end).isEqualTo(0 to 2)
        assertThat(model.commitPage(retried)).isTrue()
        assertThat(model.commitPage(rejected)).isFalse()
        assertThat(model.position).isEqualTo(2)

        val tail = requireNotNull(model.previewPage(5, 0))
        assertThat(tail.start to tail.end).isEqualTo(2 to 5)
        assertThat(model.commitPage(tail)).isTrue()
        assertThat(model.previewPage(5, 0)).isNull()
    }

    @Test
    fun aPreviewCannotCommitAfterTheViewDropsItsRemainder() {
        val model = InboxRemoteSearch()
        assertThat(model.begin()).isTrue()
        assertThat(model.finish(4)).isTrue()
        val page = requireNotNull(model.previewPage(4, 2))
        model.discard()
        assertThat(model.commitPage(page)).isFalse()
        val replacement = InboxRemoteSearch()
        assertThat(replacement.begin()).isTrue()
        assertThat(replacement.finish(4)).isTrue()
        assertThat(replacement.commitPage(page)).isFalse()
        assertThat(replacement.position).isEqualTo(0)
        assertThat(model.finish(4)).isFalse()
        assertThat(model.performed).isTrue()
        assertThat(model.hasMore).isFalse()
    }
}

class LegacyMessageListThreadingTest : RobolectricTest() {
    private val messagingController = mock<MessagingControllerWrapper>()
    private val stage = mock<(List<MessageReference>, Boolean) -> Unit>()
    private val settingsManager = mock<GeneralSettingsManager>()
    private var threadedViewEnabled = false
    private val accountId = AccountIdFactory.create()
    private val messages = listOf(MessageReference(accountId, folderId = 1L, uid = "synthetic-message"))

    @Before
    fun setUp() {
        val initialSettings = GeneralSettings(platformConfigProvider = mock())
        whenever(settingsManager.getConfig()).thenAnswer {
            val display = initialSettings.display
            initialSettings.copy(display = display.copy(inboxSettings = display.inboxSettings.copy(
                isThreadedViewEnabled = threadedViewEnabled,
            )))
        }
        startKoin {
            modules(module {
                single { messagingController }
                single { settingsManager }
            })
        }
    }

    @After
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun flatSearchKeepsIndividualActionsAfterSettingsEmissionsAndRestoration() {
        val fragment = createFragment(allowThreading = false)

        assertFalse(fragment.applyThreadingPreference(true))
        fragment.onDeleteConfirmed(messages, stage = stage)
        fragment.archiveAfterValidation(messages)

        val restored = recreateFromArguments(fragment.requireArguments())
        assertFalse(restored.applyThreadingPreference(false))
        assertFalse(restored.applyThreadingPreference(true))
        restored.onDeleteConfirmed(messages, stage = stage)
        restored.archiveAfterValidation(messages)

        verifyIndividualActions(count = 2)
    }

    @Test
    fun singleThreadDetailIsFlatEvenWhenGroupingIsRequested() {
        val fragment = createFragment(allowThreading = true, isThreadDisplay = true)

        assertFalse(fragment.applyThreadingPreference(true))
        fragment.onDeleteConfirmed(messages, stage = stage)
        fragment.archiveAfterValidation(messages)

        verifyIndividualActions()
    }

    @Test
    fun restoredOrdinaryFolderCanSwitchBetweenThreadAndMessageActions() {
        val original = createFragment(allowThreading = true)
        val fragment = recreateFromArguments(original.requireArguments())

        assertTrue(fragment.applyThreadingPreference(true))
        assertFalse(fragment.applyThreadingPreference(true))
        fragment.onDeleteConfirmed(messages, stage = stage)
        fragment.archiveAfterValidation(messages)

        assertTrue(fragment.applyThreadingPreference(false))
        fragment.onDeleteConfirmed(messages, stage = stage)
        fragment.archiveAfterValidation(messages)

        verify(stage).invoke(messages, true)
        verify(messagingController).archiveThreads(messages)
        verify(stage).invoke(messages, false)
        verify(messagingController).archiveMessages(messages)
    }

    @Test
    fun confirmedIndividualDeleteKeepsOriginalScopeAfterGroupingChanges() {
        val fragment = createFragment(allowThreading = true)
        assertTrue(fragment.applyThreadingPreference(true))

        fragment.onDeleteConfirmed(messages, threaded = false, stage = stage)

        verify(stage).invoke(messages, false)
        verify(stage, never()).invoke(messages, true)
    }

    @Test
    fun restoredOrdinaryFolderStartsWithCurrentPreferenceBeforeASettingsEmission() {
        val oldFlat = createFragment(allowThreading = true)
        val oldGrouped = createFragment(allowThreading = true, initiallyThreaded = true)

        threadedViewEnabled = true
        val restoredGrouped = recreateFromArguments(oldFlat.requireArguments())
        restoredGrouped.applyCurrentThreadingPreference()
        restoredGrouped.onDeleteConfirmed(messages, stage = stage)
        restoredGrouped.archiveAfterValidation(messages)

        threadedViewEnabled = false
        val restoredFlat = recreateFromArguments(oldGrouped.requireArguments())
        restoredFlat.applyCurrentThreadingPreference()
        restoredFlat.onDeleteConfirmed(messages, stage = stage)
        restoredFlat.archiveAfterValidation(messages)

        verify(stage).invoke(messages, true)
        verify(messagingController).archiveThreads(messages)
        verify(stage).invoke(messages, false)
        verify(messagingController).archiveMessages(messages)
    }

    @Test
    fun olderFlatBundleWithoutCapabilityCannotStartGrouping() {
        val fragment = createFragment(allowThreading = false)
        val olderArguments = Bundle(fragment.requireArguments()).apply { remove("allowThreading") }
        val restored = recreateFromArguments(olderArguments)

        assertFalse(restored.applyThreadingPreference(true))
        restored.onDeleteConfirmed(messages, stage = stage)
        restored.archiveAfterValidation(messages)

        verifyIndividualActions()
    }

    private fun createFragment(
        allowThreading: Boolean,
        isThreadDisplay: Boolean = false,
        initiallyThreaded: Boolean = false,
    ): LegacyMessageListFragment {
        val search = LocalMessageSearch().apply { addAccountId(accountId) }
        return LegacyMessageListFragment.newInstance(
            search = search,
            isThreadDisplay = isThreadDisplay,
            threadedList = initiallyThreaded,
            allowThreading = allowThreading,
        )
    }

    private fun recreateFromArguments(arguments: Bundle): LegacyMessageListFragment {
        val parcel = Parcel.obtain()
        try {
            parcel.writeBundle(arguments)
            parcel.setDataPosition(0)
            return LegacyMessageListFragment().apply {
                this.arguments = requireNotNull(parcel.readBundle(javaClass.classLoader))
            }
        } finally {
            parcel.recycle()
        }
    }

    private fun verifyIndividualActions(count: Int = 1) {
        verify(stage, times(count)).invoke(messages, false)
        verify(messagingController, times(count)).archiveMessages(messages)
        verify(stage, never()).invoke(messages, true)
        verify(messagingController, never()).archiveThreads(messages)
    }
}

class MessageListEmptyStateTest {

    @Test
    fun `of should return no results for a search even if folders are unsynced`() {
        val result = MessageListEmptyState.of(isSearch = true, hasUnsyncedFolders = true, isPullToSyncAllowed = true)

        assertThat(result).isEqualTo(MessageListEmptyState.NO_RESULTS)
    }

    @Test
    fun `of should ask to pull down when folders are unsynced and pull to sync is allowed`() {
        val result = MessageListEmptyState.of(isSearch = false, hasUnsyncedFolders = true, isPullToSyncAllowed = true)

        assertThat(result).isEqualTo(MessageListEmptyState.NOT_SYNCED_PULL_TO_SYNC)
    }

    @Test
    fun `of should not ask to pull down when folders are unsynced but pull to sync isn't allowed`() {
        val result = MessageListEmptyState.of(isSearch = false, hasUnsyncedFolders = true, isPullToSyncAllowed = false)

        assertThat(result).isEqualTo(MessageListEmptyState.NOT_SYNCED)
    }

    @Test
    fun `of should return no messages when all folders are synced`() {
        val result = MessageListEmptyState.of(isSearch = false, hasUnsyncedFolders = false, isPullToSyncAllowed = true)

        assertThat(result).isEqualTo(MessageListEmptyState.NO_MESSAGES)
    }
}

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

class UnifiedFolderTitleTest : RobolectricTest() {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `should name each unified folder after its special folder`() {
        val titles = FolderRole.entries.associateWith { role ->
            context.getString(LocalMessageSearch.createUnifiedSearch(role).unifiedFolderTitleResId)
        }

        assertThat(titles).isEqualTo(
            mapOf(
                FolderRole.INBOX to "Unified Inbox",
                FolderRole.OUTBOX to "Unified Outbox",
                FolderRole.SENT to "Unified Sent",
                FolderRole.TRASH to "Unified Trash",
                FolderRole.DRAFTS to "Unified Drafts",
                FolderRole.ARCHIVE to "Unified Archive",
                FolderRole.SPAM to "Unified Spam",
            ),
        )
    }
}
