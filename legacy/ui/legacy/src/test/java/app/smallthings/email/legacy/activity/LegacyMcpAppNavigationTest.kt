package app.smallthings.email.legacy.activity

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import app.smallthings.email.compat.legacy.mailstore.FolderSettingSnapshot
import app.smallthings.email.compat.legacy.mailstore.ListenableMessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStore
import app.smallthings.email.compat.legacy.mailstore.MessageStoreFactory
import app.smallthings.email.compat.legacy.mailstore.MessageStoreManager
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccount
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.feature.mcp.api.McpAppNavigationException
import app.smallthings.email.feature.mcp.api.McpReaderFormat
import app.smallthings.email.legacy.controller.MessagingController
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.ui.base.AppLanguageManager
import app.smallthings.email.legacy.ui.messageview.MessageViewContainerFragment
import app.smallthings.email.legacy.ui.messageview.MessageViewFragment
import app.smallthings.email.legacy.ui.settings.SettingsActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LegacyMcpAppNavigationTest {
    private val accountId = AccountIdFactory.create()
    private val account = mock<LegacyAccount>()
    private val accounts = mock<LegacyAccountManager>()
    private val store = mock<MessageStore>()
    private val messaging = mock<MessagingController>()
    private val message = mock<LocalMessage>()
    private val storeFactory = mock<MessageStoreFactory>()
    private val application = ApplicationProvider.getApplicationContext<Application>()

    init {
        whenever(account.id).thenReturn(accountId)
        whenever(account.isFinishedSetup).thenReturn(true)
        whenever(account.draftsFolderId).thenReturn(8L)
        whenever(accounts.findAll()).thenReturn(listOf(account))
        whenever(storeFactory.create(accountId)).thenReturn(ListenableMessageStore(store, Dispatchers.Unconfined))
        whenever(store.getFolder<String>(eq(8L), any())).thenReturn("folder-revision")
        whenever(messaging.loadMessageMetadata(accountId, 8L, "local-uid")).thenReturn(message)
        whenever(message.databaseId).thenReturn(21L)
        whenever(message.messagePartId).thenReturn(31L)
        whenever(
            store.getMessages<String>(
                eq("messages.id = ? AND messages.folder_id = ?"),
                eq(arrayOf("21", "8")),
                eq("messages.id LIMIT 2"),
                any(),
            ),
        ).thenReturn(listOf("local-uid"))
    }

    @Test
    fun `reply all launches the native composer inside the authorization gate`() = runTest {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            var calls = 0

            val status = navigation(activity).prepare("reply_all", accountId.toString(), 8, 21).launch { launch ->
                assertNull(shadowOf(activity).nextStartedActivity)
                calls++
                launch()
            }

            assertEquals(1, calls)
            assertEquals("launch_requested", status)
            val intent = shadowOf(activity).nextStartedActivity
            assertEquals(MessageCompose::class.java.name, intent.component?.className)
            assertEquals(MessageCompose.ACTION_REPLY_ALL, intent.action)
            val reference = MessageReference.parse(intent.getStringExtra(MessageCompose.EXTRA_MESSAGE_REFERENCE))
            assertEquals(MessageReference(accountId, 8, "local-uid"), reference)
        }
    }

    @Test
    fun `folder settings launch carries the selected account and folder and rechecks removal`() = runTest {
        Robolectric.buildActivity(Activity::class.java).setup().use { host ->
            val activity = host.get()
            val nav = navigation(activity)
            whenever(store.folderSettingSnapshot(8L)).thenReturn(FolderSettingSnapshot("original", emptyMap()))
            val prepared = nav.prepare("folder_settings", accountId.toString(), 8, null)
            assertEquals("launch_requested", prepared.launch { it() })
            val intent = shadowOf(activity).nextStartedActivity
            assertEquals(app.smallthings.email.legacy.ui.managefolders.ManageFoldersActivity::class.java.name,
                intent.component?.className)
            assertEquals(accountId.toString(), intent.getStringExtra("account"))
            assertEquals(8L, intent.getLongExtra("folderId", 0))
            whenever(store.getFolder<String>(eq(8L), any())).thenReturn(null)
            val failure = runCatching { prepared.launch { error("unexpected gate") } }.exceptionOrNull()
            assertEquals("folder_unavailable", (failure as? McpAppNavigationException)?.code)
            assertNull(shadowOf(activity).nextStartedActivity)
        }
    }

    @Test
    fun `replacement folder with identical local and server identity cannot inherit a prepared settings launch`() = runTest {
        Robolectric.buildActivity(Activity::class.java).setup().use { host ->
            val activity = host.get()
            whenever(store.folderSettingSnapshot(8L)).thenReturn(FolderSettingSnapshot("original", emptyMap()))
            val prepared = navigation(activity).prepare("folder_settings", accountId.toString(), 8, null)
            whenever(store.folderSettingSnapshot(8L)).thenReturn(FolderSettingSnapshot("replacement", emptyMap()))
            val failure = runCatching { prepared.launch { error("unexpected gate") } }.exceptionOrNull()
            assertEquals("navigation_target_changed", (failure as? McpAppNavigationException)?.code)
            assertNull(shadowOf(activity).nextStartedActivity)
        }
    }

    @Test
    fun `revocation at the launch gate prevents a start`() = runTest {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val failure = runCatching {
                navigation(activity).prepare("settings", null, null, null).launch {
                    throw IllegalStateException("connection_revoked")
                }
            }.exceptionOrNull()

            assertEquals("connection_revoked", failure?.message)
            assertNull(shadowOf(activity).nextStartedActivity)
        }
    }

    @Test
    fun `unknown stable message ID and unexpected arguments never reach the gate`() = runTest {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val navigation = navigation(activity)
            val unexpectedArguments = runCatching {
                navigation.prepare("settings", accountId.toString(), null, null).launch { error("unexpected gate") }
            }.exceptionOrNull()
            val unknownMessage = runCatching {
                navigation.prepare("draft", accountId.toString(), 8, 22).launch { error("unexpected gate") }
            }.exceptionOrNull()

            assertEquals("invalid_navigation_target", (unexpectedArguments as? McpAppNavigationException)?.code)
            assertEquals("message_not_found", (unknownMessage as? McpAppNavigationException)?.code)
            assertNull(shadowOf(activity).nextStartedActivity)
        }
    }

    @Test
    fun `background request on Android 10 or later requires foreground before commit`() = runTest {
        val failure = runCatching {
            navigation(null).prepare("settings", null, null, null).launch { error("unexpected gate") }
        }.exceptionOrNull()

        assertEquals("foreground_required", (failure as? McpAppNavigationException)?.code)
        assertNull(shadowOf(application).nextStartedActivity)
    }

    @Test
    @Config(sdk = [28])
    fun `background request on Android 9 uses an explicit new task`() = runTest {
        val status = navigation(null).prepare("settings", null, null, null).launch { it() }

        assertEquals("launch_requested", status)
        val intent = shadowOf(application).nextStartedActivity
        assertEquals(SettingsActivity::class.java.name, intent.component?.className)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun `new draft revision after preparation prevents launch`() = runTest {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val prepared = navigation(activity).prepare("draft", accountId.toString(), 8, 21)
            whenever(message.messagePartId).thenReturn(32L)

            val failure = runCatching { prepared.launch { error("unexpected gate") } }.exceptionOrNull()

            assertEquals("navigation_target_changed", (failure as? McpAppNavigationException)?.code)
            assertNull(shadowOf(activity).nextStartedActivity)
        }
    }

    @Test
    fun `removed folder after preparation prevents launch`() = runTest {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val prepared = navigation(activity).prepare("message", accountId.toString(), 8, 21)
            whenever(store.getFolder<String>(eq(8L), any())).thenReturn(null)

            val failure = runCatching { prepared.launch { error("unexpected gate") } }.exceptionOrNull()

            assertEquals("folder_unavailable", (failure as? McpAppNavigationException)?.code)
            assertNull(shadowOf(activity).nextStartedActivity)
        }
    }

    @Test
    fun `message deleted after preparation prevents launch`() = runTest {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val prepared = navigation(activity).prepare("message", accountId.toString(), 8, 21)
            whenever(message.isSet(Flag.DELETED)).thenReturn(true)

            val failure = runCatching { prepared.launch { error("unexpected gate") } }.exceptionOrNull()

            assertEquals("message_not_found", (failure as? McpAppNavigationException)?.code)
            assertNull(shadowOf(activity).nextStartedActivity)
        }
    }

    @Test
    fun `known Android rejection is a typed dispatch failure`() = runTest {
        val activity = mock<Activity>()
        doThrow(ActivityNotFoundException()).whenever(activity).startActivity(any<Intent>())

        val failure = runCatching {
            navigation(activity).prepare("settings", null, null, null).launch { it() }
        }.exceptionOrNull()

        assertEquals("navigation_unavailable", (failure as? McpAppNavigationException)?.code)
    }

    @Test
    @Config(sdk = [28])
    fun `reader format revalidates a changed MIME root before entering the gate`() = runTest {
        val home = mock<MessageHomeActivity>()
        val reader = mock<MessageViewFragment>()
        val reference = MessageReference(accountId, 8L, "local-uid")
        whenever(home.readerForMcpFormat()).thenReturn(reader)
        whenever(reader.mcpReaderFormatRevision(reference, 21, 31)).thenReturn("reader-session")
        val prepared = navigation(home).prepareReaderFormat(accountId.toString(), 8, 21, McpReaderFormat.PLAIN)
        whenever(message.messagePartId).thenReturn(32L)

        val failure = runCatching { prepared.launch { error("unexpected gate") } }.exceptionOrNull()

        assertEquals("navigation_target_changed", (failure as? McpAppNavigationException)?.code)
        verify(reader).mcpReaderFormatRevision(reference, 21, 31)
        verifyNoMoreInteractions(reader)
    }

    @Test
    @Config(sdk = [28])
    fun `reader format passes only the bound owner data and rejects a retired reader at dispatch`() = runTest {
        val home = mock<MessageHomeActivity>()
        val reader = mock<MessageViewFragment>()
        val reference = MessageReference(accountId, 8L, "local-uid")
        whenever(home.readerForMcpFormat()).thenReturn(reader)
        whenever(reader.mcpReaderFormatRevision(reference, 21, 31)).thenReturn("reader-session")
        whenever(reader.applyMcpReaderFormat(reference, 21, 31, "reader-session", McpReaderFormat.PLAIN)).thenReturn("format_requested")
        val nav = navigation(home)
        val prepared = nav.prepareReaderFormat(accountId.toString(), 8, 21, McpReaderFormat.PLAIN)
        assertEquals("format_requested", prepared.launch { it() })

        val failure = runCatching {
            prepared.launch {
                whenever(home.readerForMcpFormat()).thenReturn(null)
                it()
            }
        }.exceptionOrNull()

        assertEquals("reader_not_active", (failure as? McpAppNavigationException)?.code)
        verify(reader).mcpReaderFormatRevision(reference, 21, 31)
        verify(reader).applyMcpReaderFormat(reference, 21, 31, "reader-session", McpReaderFormat.PLAIN)
        verifyNoMoreInteractions(reader)
        val other = mock<Activity>()
        val unavailable = runCatching {
            navigation(other).prepareReaderFormat(accountId.toString(), 8, 21, McpReaderFormat.PLAIN)
        }.exceptionOrNull()
        assertEquals("reader_not_active", (unavailable as? McpAppNavigationException)?.code)
        verifyNoInteractions(other)
    }

    @Test
    @Config(sdk = [28])
    fun `reader format host accepts split reader and rejects placeholder list and active input`() {
        startKoin {
            modules(module { single<AppLanguageManager> { mock() } })
        }
        try {
            val home = Robolectric.buildActivity(ReaderFormatHome::class.java).get()
            val lifecycle = mock<Lifecycle>()
            whenever(lifecycle.currentState).thenReturn(Lifecycle.State.RESUMED)
            home.readerFormatLifecycle = lifecycle
            ReflectionHelpers.setField(home, "displayMode", MessageHomeActivity.DisplayMode.SPLIT_VIEW)
            assertNull(home.readerForMcpFormat())

            val container = mock<MessageViewContainerFragment>()
            val reader = mock<MessageViewFragment>()
            whenever(container.readerForMcpFormat()).thenReturn(reader)
            ReflectionHelpers.setField(home, "messageViewContainerFragment", container)
            assertSame(reader, home.readerForMcpFormat())
            ReflectionHelpers.setField(home, "touchingWindow", true)
            assertNull(home.readerForMcpFormat())
            ReflectionHelpers.setField(home, "touchingWindow", false)
            home.readerWindowFocused = false
            assertNull(home.readerForMcpFormat())
            home.readerWindowFocused = true
            ReflectionHelpers.setField(home, "displayMode", MessageHomeActivity.DisplayMode.MESSAGE_LIST)
            assertNull(home.readerForMcpFormat())
        } finally {
            stopKoin()
        }
    }

    class ReaderFormatHome : MessageHomeActivity() {
        var readerFormatLifecycle: Lifecycle? = null
        var readerWindowFocused = true
        override val lifecycle: Lifecycle get() = readerFormatLifecycle ?: super.lifecycle
        override val isDrawerEnabled = false
        override fun hasWindowFocus(): Boolean = readerWindowFocused
    }

    private fun navigation(activity: Activity?) = LegacyMcpAppNavigation(
        application, { activity }, accounts, MessageStoreManager(storeFactory), messaging,
        ioDispatcher = Dispatchers.Unconfined,
        mainDispatcher = Dispatchers.Unconfined,
    )
}
