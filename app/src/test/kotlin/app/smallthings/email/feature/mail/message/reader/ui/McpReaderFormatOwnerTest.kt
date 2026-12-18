package app.smallthings.email.legacy.ui.messageview

import android.view.View
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.mcp.api.McpAppNavigationException
import app.smallthings.email.feature.mcp.api.McpReaderFormat
import app.smallthings.email.legacy.UiFakeLegacyAccount
import app.smallthings.email.legacy.LegacyUiRobolectricTest
import app.smallthings.email.legacy.activity.MessageLoaderHelper
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@Config(sdk = [28])
class McpReaderFormatOwnerTest : LegacyUiRobolectricTest() {
    @Test
    fun formatUsesTheLocalReaderAndItsNormalPlainExtraction() {
        val reader = Fixture()
        val revision = reader.revision()
        assertEquals("format_requested", reader.select(revision, McpReaderFormat.PLAIN))
        assertEquals("unchanged", reader.select(revision, McpReaderFormat.PLAIN))
        verify(reader.loader).setIncludePlainText(true)
        assertEquals("format_requested", reader.select(revision, McpReaderFormat.HTML))
        assertEquals("unchanged", reader.select(revision, McpReaderFormat.HTML))
    }

    @Test
    fun wrongIdentityLoadingAndRetirementRejectTheSelection() {
        val reader = Fixture()
        val revision = reader.revision()
        assertNull(reader.fragment.mcpReaderFormatRevision(reader.reference.copy(folderId = 10), 21, 31))
        assertNull(reader.fragment.mcpReaderFormatRevision(reader.reference, 22, 31))
        assertNull(reader.fragment.mcpReaderFormatRevision(reader.reference, 21, 32))
        whenever(reader.message.isSet(Flag.DELETED)).thenReturn(true)
        assertEquals("reader_target_changed", reader.rejection(revision))
        whenever(reader.message.isSet(Flag.DELETED)).thenReturn(false)
        reader.setBodyPresented(false)
        assertNull(reader.fragment.mcpReaderFormatRevision(reader.reference, 21, 31))
        assertEquals("reader_target_changed", reader.rejection(revision))
        reader.setBodyPresented(true)

        // The parent can retire the selected frame without pausing the Fragment.
        reader.fragment.pauseSelectedFrame()
        val selectedAgain = reader.revision()
        assertNotEquals(revision, selectedAgain)
        assertEquals("reader_target_changed", reader.rejection(revision))

        // Activity pause also invalidates pending requests for the same message and view.
        reader.fragment.onPause()
        assertNotEquals(selectedAgain, reader.revision())
        assertEquals("reader_target_changed", reader.rejection(selectedAgain))
        verify(reader.loader, never()).setIncludePlainText(any())
    }

    @Test
    fun unavailablePartFailsWithoutChangingTheReadableMode() {
        val reader = Fixture()
        whenever(reader.loader.isReaderSourceUnavailableFor(reader.message)).thenReturn(true)
        val revision = reader.revision()
        assertEquals("reader_format_unavailable", reader.rejection(revision))
        assertEquals("unchanged", reader.select(revision, McpReaderFormat.HTML))
        verify(reader.loader, never()).setIncludePlainText(any())
    }

    private class Fixture {
        private val account = UiFakeLegacyAccount.create()
        val reference = MessageReference(account.id, 9, "fixture")
        val fragment = MessageViewFragment()
        val message = mock<LocalMessage>()
        val top = mock<MessageTopView>()
        val loader = mock<MessageLoaderHelper>()

        init {
            val accounts = mock<LegacyAccountManager>()
            whenever(accounts.tryGetLoadedAccount(account.id)).thenReturn(account)
            loadKoinModules(module { single<LegacyAccountManager> { accounts } })

            whenever(message.makeMessageReference()).thenReturn(reference)
            whenever(message.databaseId).thenReturn(21L)
            whenever(message.messagePartId).thenReturn(31L)
            val info = MessageViewInfo(
                message, true, null, null, false, "<p>Fixture</p>", null, emptyList(), null, null, null, emptyList(), null,
            )
            val root = mock<View>()
            whenever(root.isAttachedToWindow).thenReturn(true)
            whenever(root.isShown).thenReturn(true)
            whenever(root.hasWindowFocus()).thenReturn(true)
            whenever<() -> Boolean>(top.isSelectedReader).thenReturn { true }
            whenever(top.hasDisplayedMessageBody()).thenReturn(true)

            var renderPlain = false
            whenever(top.renderPlainFormat).thenAnswer { renderPlain }
            doAnswer {
                renderPlain = it.getArgument(0)
                null
            }.whenever(top).renderPlainFormat = any()
            ReflectionHelpers.setField(fragment, "mView", root)
            ReflectionHelpers.setField(fragment, "messageTopView", top)
            ReflectionHelpers.setField(fragment, "message", message)
            ReflectionHelpers.setField(fragment, "messageReference", reference)
            ReflectionHelpers.setField(fragment, "account", account)
            ReflectionHelpers.setField(fragment, "mMessageViewInfo", info)
            ReflectionHelpers.setField(fragment, "messageLoaderHelper", loader)
            setBodyPresented(true)
        }

        fun setBodyPresented(presented: Boolean) =
            ReflectionHelpers.setField(fragment, "bodyPresented", presented)

        fun revision(): String = checkNotNull(fragment.mcpReaderFormatRevision(reference, 21, 31))

        fun select(revision: String, format: McpReaderFormat): String =
            fragment.applyMcpReaderFormat(reference, 21, 31, revision, format)

        fun rejection(revision: String): String =
            (runCatching { select(revision, McpReaderFormat.PLAIN) }.exceptionOrNull() as McpAppNavigationException).code
    }
}
