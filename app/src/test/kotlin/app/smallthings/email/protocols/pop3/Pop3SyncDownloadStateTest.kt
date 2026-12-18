package app.smallthings.email.legacy.mail.store.pop3

import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.legacy.backend.api.BackendFolder
import app.smallthings.email.legacy.backend.api.BackendStorage
import app.smallthings.email.legacy.backend.api.SyncConfig
import app.smallthings.email.legacy.backend.api.SyncListener
import app.smallthings.email.legacy.backend.pop3.CommandDownloadMessage
import app.smallthings.email.legacy.backend.pop3.Pop3Sync
import app.smallthings.email.legacy.logging.Log
import app.smallthings.email.legacy.mail.MessageDownloadState
import app.smallthings.email.legacy.mail.filter.PeekableInputStream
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

    @Test
    fun cachedBodySaveNotifiesWithOriginalServerUid() = runBlocking {
        val uid = "a.001"
        val message = Pop3Message(uid).apply { setFlag(Flag.X_DOWNLOADED_FULL, true) }
        val remote = mock<Pop3Folder> {
            on { serverId } doReturn Pop3Folder.INBOX
            on { messageCount } doReturn 1
            on { getMessages(1, 1, null) } doReturn listOf(message)
        }
        val store = mock<Pop3Store> { on { getFolder(Pop3Folder.INBOX) } doReturn remote }
        val local = mock<BackendFolder>()
        whenever(local.saveMessage(message, MessageDownloadState.FULL)).thenAnswer {
            message.uid = "local"
            Unit
        }
        val storage = mock<BackendStorage> { on { getFolder(Pop3Folder.INBOX) } doReturn local }
        val listener = mock<SyncListener>()
        val config = SyncConfig(SyncConfig.ExpungePolicy.MANUALLY, null, false, 76, 25, emptySet())

        Pop3Sync("synthetic", storage, store).sync(Pop3Folder.INBOX, config, listener)

        verify(listener).syncNewMessage(eq(Pop3Folder.INBOX), eq(uid), any())
        verify(listener).syncFinished(Pop3Folder.INBOX)
    }

    @Test
    fun guardedDownloadRetrievesOnlyTheBoundUidAndDisposesADeclinedBody(): Unit = runBlocking {
        val folderName = Pop3Folder.INBOX
        val uid = "fixture-uid"
        val wire = "Content-Type: application/octet-stream\r\nContent-Transfer-Encoding: base64\r\n\r\nEQ==\r\n.\r\n"
        val connection = mock<Pop3Connection>()
        whenever(connection.isOpen).thenReturn(true)
        whenever(connection.executeSimpleCommand("STAT")).thenReturn("+OK 2 200")
        whenever(connection.inputStream).thenReturn(
            PeekableInputStream("1 other-uid\r\n2 $uid\r\n.\r\n$wire".byteInputStream(), Pop3Wire.BODY_WINDOW),
        )
        val store = mock<Pop3Store> { on { createConnection() } doReturn connection }
        val remote = Pop3Folder(store, folderName)
        whenever(store.getFolder(folderName)).thenReturn(remote)
        val storage = mock<BackendStorage>()
        lateinit var owned: File
        var callbacks = 0

        CommandDownloadMessage(storage, store).downloadCompleteMessage(folderName, uid) { message ->
            callbacks++
            org.junit.Assert.assertEquals(uid, message.uid)
            owned = (message.body as BinaryTempFileBody).file
            org.junit.Assert.assertTrue(owned.isFile)
            // The publication owner can decline when the original message has changed.
        }

        org.junit.Assert.assertEquals(1, callbacks)
        org.junit.Assert.assertFalse(owned.exists())
        verify(connection).executeSimpleCommand("RETR 2")
        verify(connection, never()).executeSimpleCommand("RETR 1")
        verify(connection).close()
        verify(storage, never()).getFolder(any())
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
        whenever(connection.supportsTop()).thenReturn(supportsTop)
        whenever(connection.isTopNotAdvertised).thenReturn(!supportsTop)
        whenever(connection.executeSimpleCommand("TOP 1 1")).thenReturn("+OK")
        whenever(connection.inputStream).thenReturn(
            PeekableInputStream(
                "1 fixture-uid\r\n.\r\n1 ${complete.length}\r\n.\r\n$received.\r\n".byteInputStream(),
                Pop3Wire.BODY_WINDOW,
            ),
        )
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
        verify(folder, never()).getAllMessagesAndEffectiveDates()
        verify(folder, never()).getMessageServerIds()
        verify(folder).saveMessage(any(), eq(expected))
        verify(listener).syncFinished(folderName)
    }
}
