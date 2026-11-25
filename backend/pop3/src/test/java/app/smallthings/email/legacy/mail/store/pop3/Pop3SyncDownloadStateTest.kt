package app.smallthings.email.legacy.mail.store.pop3

import app.smallthings.email.legacy.backend.api.BackendFolder
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.SyncConfig
import app.smallthings.email.legacy.backend.api.SyncListener
import app.smallthings.email.legacy.backend.pop3.Pop3Sync
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.internet.BinaryTempFileBody
import java.io.File
import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.logging.testing.TestLogger
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class Pop3SyncDownloadStateTest {
    @Before
    fun setUp() {
        try {
            Log.logger
        } catch (_: UninitializedPropertyAccessException) {
            Log.logger = TestLogger()
        }
        BinaryTempFileBody.setTempDirectory(File(System.getProperty("java.io.tmpdir")))
    }

    @Test
    fun completeRetrFallbackPersistsFullMessage() {
        syncLargeMessage(false, MessageDownloadState.FULL)
    }

    @Test
    fun boundedTopPersistsPartialMessage() {
        syncLargeMessage(true, MessageDownloadState.PARTIAL)
    }

    private fun syncLargeMessage(supportsTop: Boolean, expected: MessageDownloadState) = runBlocking {
        val folderName = Pop3Folder.INBOX
        val header = "Subject: synthetic\r\nContent-Type: text/plain\r\n\r\n"
        val firstLine = "x".repeat(70) + "\r\n"
        val complete = header + firstLine.repeat(4)
        val received = if (supportsTop) header + firstLine else complete
        val connection = mock<Pop3Connection>()
        whenever(connection.isOpen).thenReturn(true)
        whenever(connection.executeSimpleCommand("STAT")).thenReturn("+OK 1 ${complete.length}")
        whenever(connection.readLine()).thenReturn("1 fixture-uid", ".", "1 ${complete.length}", ".")
        whenever(connection.supportsTop()).thenReturn(supportsTop)
        whenever(connection.isTopNotAdvertised).thenReturn(!supportsTop)
        whenever(connection.executeSimpleCommand("TOP 1 1")).thenReturn("+OK")
        whenever(connection.inputStream).thenReturn((received + ".\r\n").byteInputStream())
        val store = mock<Pop3Store> { on { createConnection() } doReturn connection }
        val remote = Pop3Folder(store, folderName)
        whenever(store.getFolder(folderName)).thenReturn(remote)
        val folder = mock<BackendFolder>()
        val storage = mock<BackendStorage> { on { getFolder(folderName) } doReturn folder }
        val listener = mock<SyncListener>()
        val config = SyncConfig(SyncConfig.ExpungePolicy.MANUALLY, null, false, 76, 25, emptySet())

        Pop3Sync("synthetic", storage, store).sync(folderName, config, listener)

        verify(connection).executeSimpleCommand(if (supportsTop) "TOP 1 1" else "RETR 1")
        verify(connection, never()).executeSimpleCommand(if (supportsTop) "RETR 1" else "TOP 1 1")
        verify(folder).saveMessage(any(), eq(expected))
        verify(listener).syncFinished(folderName)
    }
}
