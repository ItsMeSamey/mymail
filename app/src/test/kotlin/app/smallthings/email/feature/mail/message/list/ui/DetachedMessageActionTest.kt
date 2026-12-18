package app.smallthings.email.legacy.ui.messagelist

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.result.ActivityResultLauncher
import androidx.fragment.app.Fragment
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.controller.MessagingControllerWrapper
import app.smallthings.email.legacy.ui.choosefolder.ChooseFolderActivity
import app.smallthings.email.legacy.ui.choosefolder.ChooseFolderResultContract
import app.smallthings.email.legacy.ui.choosefolder.ListFolderChoiceContract
import app.smallthings.email.legacy.ui.messageview.LastSelectedFolderStore
import app.smallthings.email.android.R
import java.lang.reflect.InvocationTargetException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers

@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class DetachedMessageActionTest : RobolectricTest() {
    @Test
    fun folderResultRequiresBothAPositiveDestinationAndItsDisplayName() {
        val contract = ChooseFolderResultContract(ChooseFolderActivity.Action.MOVE)
        val result = Intent()
        assertNull(contract.parseResult(Activity.RESULT_OK, result))
        result.putExtra(ChooseFolderActivity.RESULT_SELECTED_FOLDER_ID, Long.MAX_VALUE)
        assertNull(contract.parseResult(Activity.RESULT_OK, result))
        result.putExtra(ChooseFolderActivity.RESULT_FOLDER_DISPLAY_NAME, "Local")
        assertNull(contract.parseResult(Activity.RESULT_CANCELED, result))
        assertEquals(ChooseFolderResultContract.Result(Long.MAX_VALUE, "Local", null), contract.parseResult(Activity.RESULT_OK, result))
        for (id in listOf(-1L, 0L)) {
            result.putExtra(ChooseFolderActivity.RESULT_SELECTED_FOLDER_ID, id)
            assertNull(contract.parseResult(Activity.RESULT_OK, result))
        }
    }

    private val accountId = AccountIdFactory.of("00000000-0000-4000-8000-000000009077")
    private val message = MessageReference(accountId, 1L, "test-message")
    private val messages = listOf(message)
    private val account: LegacyAccount = mock()
    private val accountManager: LegacyAccountManager = mock()
    private val messagingController: MessagingControllerWrapper = mock()

    private val recentFolders = LastSelectedFolderStore()

    @Before
    fun setUp() {
        whenever(account.id).thenReturn(accountId)
        whenever(accountManager.findById(accountId)).thenReturn(account)
        whenever(messagingController.isMoveCapable(accountId)).thenReturn(true)
        whenever(messagingController.isCopyCapable(accountId)).thenReturn(true)
        startKoin {
            modules(
                module {
                    single { accountManager }
                    single { messagingController }
                    single { recentFolders }
                },
            )
        }
    }

    @After
    fun tearDown() {
        stopKoin()
    }

    @Test
    fun searchMoveAndCopyExcludeOnlyTheFolderSharedByAllSelectedMessages() {
        val owner = Robolectric.buildActivity(ActionHostActivity::class.java).setup()
        try {
            val fragment = LegacyMessageListFragment()
            owner.get().supportFragmentManager.beginTransaction()
                .add(fragment, "search-actions")
                .setMaxLifecycle(fragment, Lifecycle.State.INITIALIZED)
                .commitNow()
            val second = message.copy(uid = "test-second")
            val otherFolder = second.copy(folderId = 2L)
            for (ref in listOf(message, second, otherFolder)) {
                whenever(messagingController.isMoveCapable(ref)).thenReturn(true)
                whenever(messagingController.isCopyCapable(ref)).thenReturn(true)
            }
            for (action in listOf("Move", "Copy")) {
                val launcher = mock<ActivityResultLauncher<ChooseFolderResultContract.Input>>()
                org.robolectric.util.ReflectionHelpers.setField(fragment, "chooseFolderFor${action}Launcher", launcher)
                val input = argumentCaptor<ChooseFolderResultContract.Input>()
                for ((selection, expectedSource) in listOf(
                    listOf(message) to message.folderId,
                    listOf(message, second) to message.folderId,
                    listOf(message, otherFolder) to null,
                )) {
                    invoke(fragment, "on$action", arrayOf(List::class.java), selection)
                    verify(launcher).launch(input.capture())
                    assertEquals(accountId, input.lastValue.accountId)
                    assertEquals(expectedSource, input.lastValue.currentFolderId)
                    invokeFolderResult(fragment, action.uppercase(), input.lastValue.requestId, null)
                    clearInvocations(launcher)
                }
            }
        } finally {
            owner.pause().stop().destroy()
        }
    }

    @Test
    fun unifiedSelectionChecksTheActualAccountsBeforeOpeningEitherPicker() {
        val host = Robolectric.buildActivity(ActionHostActivity::class.java).setup()
        try {
            val fragment = LegacyMessageListFragment()
            host.get().supportFragmentManager.beginTransaction()
                .add(fragment, "unified").setMaxLifecycle(fragment, Lifecycle.State.INITIALIZED).commitNow()
            val otherId = AccountIdFactory.of("00000000-0000-4000-8000-000000009078")
            val other = message.copy(accountId = otherId)
            val otherAccount = mock<LegacyAccount>()
            whenever(otherAccount.id).thenReturn(otherId)
            whenever(accountManager.findById(otherId)).thenReturn(otherAccount)
            whenever(messagingController.isMoveCapable(otherId)).thenReturn(true)
            whenever(messagingController.isCopyCapable(otherId)).thenReturn(false)
            configureMessageCapability(true)
            whenever(messagingController.isMoveCapable(other)).thenReturn(true)
            whenever(messagingController.isCopyCapable(other)).thenReturn(true)
            val adapter = mock<MessageListAdapter>()
            val rows = listOf(message, other).map { ref ->
                mock<MessageListItem>().also {
                    whenever(it.messageReference).thenReturn(ref)
                    whenever(it.account).thenReturn(if (ref.accountId == accountId) account else otherAccount)
                    whenever(it.folderId).thenReturn(ref.folderId)
                }
            }
            val mode = mock<androidx.appcompat.view.ActionMode>()
            val menu = androidx.appcompat.view.menu.MenuBuilder(host.get())
            androidx.appcompat.view.SupportMenuInflater(host.get()).inflate(R.menu.message_list_context_menu, menu)
            org.robolectric.util.ReflectionHelpers.setField(fragment, "adapter", adapter)
            val callback = fragment.ActionModeCallback()
            for (initialSingleAccount in listOf(false, true)) {
                org.robolectric.util.ReflectionHelpers.setField(fragment, "isSingleAccountMode", initialSingleAccount)
                for ((selection, visible) in listOf(
                    rows to (false to false),
                    listOf(rows[0]) to (true to true),
                    listOf(rows[1]) to (true to false),
                )) {
                    whenever(adapter.selectedMessages).thenReturn(selection)
                    callback.onPrepareActionMode(mode, menu)
                    assertEquals(visible.first, menu.findItem(R.id.move).isVisible)
                    assertEquals(visible.second, menu.findItem(R.id.copy).isVisible)
                }
                whenever(rows[1].isInOutbox).thenReturn(true)
                callback.onPrepareActionMode(mode, menu)
                assertFalse(menu.findItem(R.id.move).isVisible)
                assertFalse(menu.findItem(R.id.copy).isVisible)
                whenever(rows[1].isInOutbox).thenReturn(false)
            }
            for (action in listOf("Move", "Copy")) {
                val launcher = mock<ActivityResultLauncher<ChooseFolderResultContract.Input>>()
                org.robolectric.util.ReflectionHelpers.setField(fragment, "chooseFolderFor${action}Launcher", launcher)
                invoke(fragment, "on$action", arrayOf(List::class.java), listOf(message, other))
                verifyNoInteractions(launcher)
            }
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test
    fun restoredPickerRequiresOriginalOwnerBeforeRememberingOrDispatchingDestination() {
        val host = Robolectric.buildActivity(ActionHostActivity::class.java).setup()
        try {
            val fragment = LegacyMessageListFragment()
            host.get().supportFragmentManager.beginTransaction()
                .add(fragment, "restored-picker").setMaxLifecycle(fragment, Lifecycle.State.INITIALIZED).commitNow()
            val vm = mock<MessageListViewModel>()
            whenever(vm.selectionState).thenReturn(MessageListSelectionState())
            org.robolectric.util.ReflectionHelpers.setField(fragment, "legacyViewModel\$delegate", lazyOf(vm))
            val otherId = AccountIdFactory.of("00000000-0000-4000-8000-000000009078")
            val other = message.copy(accountId = otherId)
            val destination = 2L
            val result = ChooseFolderResultContract.Result(destination, "Deleted Items", message.toIdentityString())
            fun restore(selected: List<MessageReference>, requestId: String = "current", op: String = "MOVE") {
                val state = Bundle().apply {
                    putStringArray("activeMessages", selected.map { it.toIdentityString() }.toTypedArray())
                    putString("activeFolderOperation", op)
                    putString("activeFolderRequestId", requestId)
                }
                invoke(fragment, "restoreInstanceState", arrayOf(Bundle::class.java), state)
            }
            // The two stores use equal numeric folder IDs and may have equal UIDs.
            restore(listOf(message, other))
            invokeFolderResult(fragment, "MOVE", "current", result)
            restore(listOf(other.copy(folderId = destination)), requestId = "newer")
            invokeFolderResult(fragment, "MOVE", "current", result)
            restore(listOf(message), op = "OBSOLETE")
            invokeFolderResult(fragment, "MOVE", "current", result)
            restore(listOf(message))
            invokeFolderResult(fragment, "MOVE", "current", null)
            invokeFolderResult(fragment, "MOVE", "current", result)
            assertNull(recentFolders.get(accountId))
            assertNull(recentFolders.get(otherId))
            verifyNoInteractions(messagingController)

            configureMessageCapability(true)
            val alreadyThere = message.copy(folderId = destination)
            whenever(messagingController.isMoveCapable(alreadyThere)).thenReturn(true)
            restore(listOf(message, alreadyThere))
            invokeFolderResult(fragment, "MOVE", "abandoned", null)
            invokeFolderResult(fragment, "MOVE", "abandoned", result)
            invokeFolderResult(fragment, "COPY", "current", result)
            invokeFolderResult(fragment, "MOVE", "current", result)
            verify(messagingController).moveMessages(accountId, message.folderId, listOf(message), destination)
            assertEquals(destination, recentFolders.get(accountId))
            assertNull(recentFolders.get(otherId))
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test
    fun explicitReselectionReplacesAbandonedPickerAndOldRepliesCannotMoveNewRows() {
        val host = Robolectric.buildActivity(ActionHostActivity::class.java).setup()
        try {
            val fragment = LegacyMessageListFragment()
            host.get().supportFragmentManager.beginTransaction()
                .add(fragment, "reselection").setMaxLifecycle(fragment, Lifecycle.State.INITIALIZED).commitNow()
            val launcher = mock<ActivityResultLauncher<ChooseFolderResultContract.Input>>()
            org.robolectric.util.ReflectionHelpers.setField(fragment, "chooseFolderForMoveLauncher", launcher)
            val second = message.copy(uid = "second")
            configureMessageCapability(true)
            whenever(messagingController.isMoveCapable(second)).thenReturn(true)
            val captured = argumentCaptor<ChooseFolderResultContract.Input>()
            fun launch(rows: List<MessageReference>): String {
                invoke(fragment, "onMove", arrayOf(List::class.java), rows)
                verify(launcher).launch(captured.capture())
                clearInvocations(launcher)
                return requireNotNull(captured.lastValue.requestId)
            }
            val original = launch(listOf(message))
            invokeFolderResult(fragment, "MOVE", "stale", null)
            val updated = listOf(message, second)
            val replacement = launch(updated)
            assertFalse(original == replacement)
            val result = ChooseFolderResultContract.Result(2L, "Deleted Items", null)
            invokeFolderResult(fragment, "MOVE", original, result)
            invokeFolderResult(fragment, "MOVE", original, null)
            assertNull(recentFolders.get(accountId))
            invokeFolderResult(fragment, "MOVE", replacement, result)
            invokeFolderResult(fragment, "MOVE", replacement, result)
            verify(messagingController).moveMessages(accountId, message.folderId, updated, 2L)
            assertEquals(2L, recentFolders.get(accountId))
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test
    fun folderContractPreservesRequestIdentityForSelectionAndCancellation() {
        val host = Robolectric.buildActivity(ActionHostActivity::class.java).setup()
        try {
            val contract = ListFolderChoiceContract(ChooseFolderActivity.Action.MOVE)
            val launch = contract.createIntent(host.get(), ChooseFolderResultContract.Input(accountId, requestId = "request"))
            val reply = Intent().putExtra(ListFolderChoiceContract.REQUEST_ID, launch.getStringExtra(ListFolderChoiceContract.REQUEST_ID))
            assertEquals(ListFolderChoiceContract.Reply("request", null), contract.parseResult(Activity.RESULT_CANCELED, reply))
            reply.putExtra(ChooseFolderActivity.RESULT_SELECTED_FOLDER_ID, 19L)
            reply.putExtra(ChooseFolderActivity.RESULT_FOLDER_DISPLAY_NAME, "Deleted Items")
            val ok = contract.parseResult(Activity.RESULT_OK, reply)
            assertEquals("request", ok.requestId)
            assertEquals(19L, ok.selection?.folderId)
        } finally {
            host.pause().stop().destroy()
        }
    }

    private fun invokeFolderResult(
        fragment: Fragment, action: String, requestId: String?, result: ChooseFolderResultContract.Result?,
    ) {
        val op = operation(fragment, action)
        val reply = ListFolderChoiceContract.Reply(requestId, result)
        invoke(fragment, "handleChooseFolderResult", arrayOf(ListFolderChoiceContract.Reply::class.java, op.javaClass), reply, op)
    }

    @Test
    fun returningToFullyActiveMailboxRearmsIdleProjectionWithoutAnotherListPublication() {
        val fragment = LegacyMessageListFragment()
        val projections = mock<FolderProjectionPreparation>()
        org.robolectric.util.ReflectionHelpers.setField(fragment, "folderProjections", projections)
        fragment.onFullyActive()
        verify(projections).schedule()
    }

    @Test
    fun expandingSplitDoesNotConsumeTheRowForKeyboardBackAndTouchNeverRestoresIt() {
        val fragment = LegacyMessageListFragment()
        val list = mock<RecyclerView>()
        ReflectionHelpers.setField(fragment, "recyclerView", list)
        ReflectionHelpers.setField(fragment, "activeMessage", message)
        fun origin() = ReflectionHelpers.getField<MessageReference?>(fragment, "keyboardReaderOrigin")

        whenever(list.isInTouchMode).thenReturn(false)
        fragment.rememberReaderRowFocus()
        fragment.onFullyActive(restoreKeyboardFocus = false)
        assertEquals(message, origin())
        verify(list, never()).isShown

        fragment.onFullyActive()
        assertNull(origin())
        verify(list).isShown

        whenever(list.isInTouchMode).thenReturn(true)
        fragment.rememberReaderRowFocus()
        assertNull(origin())
    }

    @Test
    fun syncCompletionRearmsMailboxAfterLastPublicationDuringRefresh() {
        val owner = Robolectric.buildActivity(ActionHostActivity::class.java).setup()
        try {
            val fragment = LegacyMessageListFragment()
            val projections = mock<FolderProjectionPreparation>()
            val sync = mock<app.smallthings.email.legacy.controller.HomeMailSynchronizer>()
            val surface = androidx.swiperefreshlayout.widget.SwipeRefreshLayout(owner.get())
            owner.get().setContentView(surface)
            org.robolectric.util.ReflectionHelpers.setField(fragment, "folderProjections", projections)
            org.robolectric.util.ReflectionHelpers.setField(fragment, "swipeRefreshLayout", surface)
            org.robolectric.util.ReflectionHelpers.setField(fragment, "accountIds", arrayOf(accountId))
            org.robolectric.util.ReflectionHelpers.setField(fragment, "homeMailSynchronizer\$delegate", lazyOf(sync))
            org.robolectric.util.ReflectionHelpers.setField(fragment, "localSearch", mock<app.smallthings.email.feature.search.legacy.LocalMessageSearch>())
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(fragment, "checkMail")
            val finish = org.mockito.kotlin.argumentCaptor<(Boolean) -> Unit>()
            verify(sync).synchronize(org.mockito.kotlin.eq(setOf(accountId)), org.mockito.kotlin.isNull(),
                org.mockito.kotlin.eq(emptyMap()), org.mockito.kotlin.any(), finish.capture())
            verify(projections).interrupt()
            projections.publish(mock(), accountId.toString(), 1L)
            verify(projections, never()).schedule()
            finish.firstValue(true)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            verify(projections).schedule()
        } finally {
            owner.pause().stop().destroy()
        }
    }

    @Test
    fun singleMessageOverflowOpensTheExactPlainTargetAndRejectsStaleOrAmbiguousSelections() {
        val owner = Robolectric.buildActivity(ActionHostActivity::class.java).setup()
        try {
            val fragment = LegacyMessageListFragment()
            val listener = mock<MessageListFragmentListener>()
            val adapter = mock<MessageListAdapter>()
            val row = mock<MessageListItem>()
            whenever(row.account).thenReturn(account)
            whenever(row.folderId).thenReturn(message.folderId)
            whenever(row.messageReference).thenReturn(message)
            whenever(row.threadCount).thenReturn(1)
            val mode = mock<androidx.appcompat.view.ActionMode>()
            val menu = androidx.appcompat.view.menu.MenuBuilder(owner.get())
            androidx.appcompat.view.SupportMenuInflater(owner.get()).inflate(R.menu.message_list_context_menu, menu)
            org.robolectric.util.ReflectionHelpers.setField(fragment, "adapter", adapter)
            org.robolectric.util.ReflectionHelpers.setField(fragment, "fragmentListener", listener)
            org.robolectric.util.ReflectionHelpers.setField(fragment, "isSingleAccountMode", true)
            val callback = fragment.ActionModeCallback()
            val command = menu.findItem(R.id.open_as_plain_text)
            whenever(adapter.selectedMessages).thenReturn(listOf(row))
            callback.onPrepareActionMode(mode, menu)
            assertk.assertThat(command.isVisible).isTrue()
            whenever(adapter.selectedMessages).thenReturn(listOf(row, row))
            assertk.assertThat(callback.onActionItemClicked(mode, command)).isFalse()
            callback.onPrepareActionMode(mode, menu)
            assertk.assertThat(command.isVisible).isFalse()
            whenever(adapter.selectedMessages).thenReturn(listOf(row))
            whenever(adapter.committedThreading).thenReturn(true)
            whenever(row.threadCount).thenReturn(2)
            callback.onPrepareActionMode(mode, menu)
            assertk.assertThat(command.isVisible).isFalse()
            whenever(row.threadCount).thenReturn(1)
            whenever(account.draftsFolderId).thenReturn(message.folderId)
            callback.onPrepareActionMode(mode, menu)
            assertk.assertThat(command.isVisible).isFalse()
            whenever(account.draftsFolderId).thenReturn(null)
            callback.onPrepareActionMode(mode, menu)
            assertk.assertThat(callback.onActionItemClicked(mode, command)).isTrue()
            org.mockito.kotlin.inOrder(mode, listener).apply {
                verify(mode).finish()
                verify(listener).openMessageAsPlainText(message)
            }
            verify(listener, never()).openMessage(message)
        } finally {
            owner.pause().stop().destroy()
        }
    }

    @Test
    fun `retained actions for unsynced messages are ignored after real fragment removal`() {
        assertDetachedActionsIgnored(messageCapable = false)
    }

    @Test
    fun `retained actions for synced messages are also ignored after real fragment removal`() {
        assertDetachedActionsIgnored(messageCapable = true)
    }

    @Test
    fun `attached unsynced messages retain the warning and reject the operation`() {
        configureMessageCapability(false)
        forEachAttachedAction { fragment, action, retainedAction ->
            assertFalse(checkPossible(fragment, action))
            ShadowToast.reset()

            retainedAction()

            assertEquals(1, ShadowToast.shownToastCount())
            assertEquals(
                fragment.getString(R.string.move_copy_cannot_copy_unsynced_message),
                ShadowToast.getTextOfLatestToast(),
            )
            verifyNoOperation()
        }
    }

    @Test
    fun `attached synced messages still perform copy move and archive`() {
        configureMessageCapability(true)
        forEachAttachedAction { fragment, action, retainedAction ->
            assertTrue(checkPossible(fragment, action))
            clearInvocations(accountManager, messagingController)

            retainedAction()

            when (action) {
                "COPY" -> verify(messagingController).copyMessages(accountId, message.folderId, messages, 2L)
                "MOVE" -> verify(messagingController).moveMessages(accountId, message.folderId, messages, 2L)
                "ARCHIVE" -> verify(messagingController).archiveMessages(messages)
            }
            assertEquals(0, ShadowToast.shownToastCount())
        }
    }

    private fun assertDetachedActionsIgnored(messageCapable: Boolean) {
        configureMessageCapability(messageCapable)
        forEachAttachedAction { fragment, action, retainedAction ->
            val manager = fragment.parentFragmentManager
            manager.beginTransaction().remove(fragment).commitNow()
            assertNull(fragment.activity)
            clearInvocations(accountManager, messagingController)
            ShadowToast.reset()

            // Invoke the real retained action first: the old unsynced branch crashes here in Toast.makeText.
            retainedAction()

            assertFalse(checkPossible(fragment, action))
            verifyNoInteractions(accountManager, messagingController)
            assertEquals(0, ShadowToast.shownToastCount())
        }
    }

    private fun configureMessageCapability(capable: Boolean) {
        whenever(messagingController.isMoveCapable(message)).thenReturn(capable)
        whenever(messagingController.isCopyCapable(message)).thenReturn(capable)
    }

    private fun forEachAttachedAction(block: (Fragment, String, () -> Unit) -> Unit) {
        val factories: List<() -> Fragment> = listOf(::LegacyMessageListFragment, ::MessageListFragment)
        for (factory in factories) {
            for (action in listOf("COPY", "MOVE", "ARCHIVE")) {
                val controller = Robolectric.buildActivity(ActionHostActivity::class.java).setup()
                try {
                    val activity = controller.get()
                    val fragment = factory()
                    // Attach through the real FragmentManager without creating the unrelated full mail screen.
                    activity.supportFragmentManager.beginTransaction()
                        .add(fragment, "message-action")
                        .setMaxLifecycle(fragment, Lifecycle.State.INITIALIZED)
                        .commitNow()
                    assertSame(activity, fragment.activity)
                    assertEquals(Lifecycle.State.INITIALIZED, fragment.lifecycle.currentState)
                    val retainedAction = retainAction(fragment, action)
                    clearInvocations(accountManager, messagingController)
                    ShadowToast.reset()

                    block(fragment, action, retainedAction)
                } finally {
                    controller.pause().stop().destroy()
                }
            }
        }
    }

    private fun retainAction(fragment: Fragment, action: String): () -> Unit = {
        if (action == "ARCHIVE") {
            invoke(fragment, "onArchive", arrayOf(List::class.java), messages)
        } else {
            val operation = operation(fragment, action)
            invoke(
                fragment,
                "copyOrMove",
                arrayOf(List::class.java, java.lang.Long.TYPE, operation.javaClass, java.lang.Boolean.TYPE),
                messages,
                2L,
                operation,
                false,
            )
        }
    }

    private fun checkPossible(fragment: Fragment, action: String): Boolean {
        val operation = operation(fragment, if (action == "ARCHIVE") "MOVE" else action)
        return invoke(
            fragment,
            "checkCopyOrMovePossible",
            arrayOf(List::class.java, operation.javaClass),
            messages,
            operation,
        ) as Boolean
    }

    private fun operation(@Suppress("UNUSED_PARAMETER") fragment: Fragment, name: String): Any =
        LegacyMessageListFragment::class.java.declaredClasses.single { it.simpleName == "FolderOperation" }
            .enumConstants.single { (it as Enum<*>).name == name }

    private fun invoke(fragment: Fragment, name: String, types: Array<Class<*>>, vararg arguments: Any?): Any? {
        val method = LegacyMessageListFragment::class.java.getDeclaredMethod(name, *types).apply { isAccessible = true }
        return try {
            method.invoke(fragment, *arguments)
        } catch (exception: InvocationTargetException) {
            throw exception.targetException
        }
    }

    private fun verifyNoOperation() {
        verify(messagingController, never()).copyMessages(accountId, message.folderId, messages, 2L)
        verify(messagingController, never()).moveMessages(accountId, message.folderId, messages, 2L)
        verify(messagingController, never()).archiveMessages(messages)
        verify(messagingController, never()).copyMessagesInThread(accountId, message.folderId, messages, 2L)
        verify(messagingController, never()).moveMessagesInThread(accountId, message.folderId, messages, 2L)
        verify(messagingController, never()).archiveThreads(messages)
    }

    class ActionHostActivity : FragmentActivity(), MessageListFragmentListener by mock()
}
