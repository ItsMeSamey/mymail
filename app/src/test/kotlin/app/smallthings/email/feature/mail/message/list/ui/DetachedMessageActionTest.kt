package app.smallthings.email.legacy.ui.messagelist

import androidx.fragment.app.Fragment
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.controller.MessagingControllerWrapper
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

@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class DetachedMessageActionTest : RobolectricTest() {
    private val accountId = AccountIdFactory.of("00000000-0000-4000-8000-000000009077")
    private val message = MessageReference(accountId, 1L, "test-message")
    private val messages = listOf(message)
    private val account: LegacyAccount = mock()
    private val accountManager: LegacyAccountManager = mock()
    private val messagingController: MessagingControllerWrapper = mock()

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
                },
            )
        }
    }

    @After
    fun tearDown() {
        stopKoin()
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
            verify(mode).finish()
            verify(listener).openMessageAsPlainText(message)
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

    private fun invoke(fragment: Fragment, name: String, types: Array<Class<*>>, vararg arguments: Any): Any? {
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
