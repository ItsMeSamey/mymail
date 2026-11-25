package app.smallthings.email.legacy.activity

import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.core.common.mail.Flag
import app.smallthings.email.feature.account.AccountId
import app.smallthings.email.feature.account.AccountIdFactory
import app.smallthings.email.legacy.mail.internet.MessageExtractor
import app.smallthings.email.legacy.mail.internet.MimeBodyPart
import app.smallthings.email.legacy.mailstore.BinaryMemoryBody
import app.smallthings.email.legacy.mailstore.FileBackedBody
import app.smallthings.email.legacy.mailstore.LocalFolder
import app.smallthings.email.legacy.mailstore.LocalMessage
import app.smallthings.email.legacy.ui.message.LocalMessageLoader.InitialRead
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

class SelectedReaderHtmlSourceTest {
    @get:Rule val files = TemporaryFolder()

    private val cache = ReaderHtmlCache.shared
    private val generation = cache.currentGeneration()
    private val owner = checkNotNull(cache.messageAtGeneration(generation, "owned", 1, 2, "selected"))

    @Test
    fun utf8LeaseMatchesNormalMimeDecodeIncludingBomAndMalformedBytes() {
        val bytes = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) +
            "<p>R\u00e9sum\u00e9 \uD83D\uDE00 \r\nNext line</p>".toByteArray() +
            byteArrayOf(0xf0.toByte(), 0x9f.toByte(), '!'.code.toByte())
        val part = MimeBodyPart(BinaryMemoryBody(bytes, "8bit"), "text/html; charset=utf-8; format=flowed")

        val lease = SelectedReaderHtmlSource(owner, ByteArrayInputStream(bytes), bytes.size)
        lease.use { assertEquals(MessageExtractor.getTextFromPart(part), it.readHtml()) }
    }

    @Test
    fun refusesShortOversizedAndPgpInputs() {
        val pgpHeader = "-----BEGIN PGP SIGNED MESSAGE-----"
        for ((html, expected) in listOf("short" to 6, "long" to 3, pgpHeader to pgpHeader.length)) {
            val data = html.toByteArray()
            val lease = SelectedReaderHtmlSource(owner, ByteArrayInputStream(data), expected)
            lease.use { assertNull(it.readHtml()) }
        }
    }

    @Test
    fun opensBoundedFileBodyAndRejectsLargerOrTransferEncodedBodies() {
        val bytes = ByteArray(160 * 1024) { 'a'.code.toByte() }
        val file = files.newFile().apply { writeBytes(bytes) }
        checkNotNull(SelectedReaderHtmlSource.open(message(FileBackedBody(file, "7bit")), generation)).use {
            assertEquals(bytes.size, it.readHtml()?.length)
        }
        assertNull(SelectedReaderHtmlSource.open(message(FileBackedBody(file, "base64")), generation))

        file.writeBytes(ByteArray(ReaderHtmlCache.MAX_INPUT_CHARS + 1))
        assertNull(SelectedReaderHtmlSource.open(message(FileBackedBody(file, "7bit")), generation))
    }

    @Test
    fun rejectsBodyWithoutAnAccountOwner() {
        val file = files.newFile().apply { writeText("<p>Local HTML</p>") }
        val message = message(FileBackedBody(file, "7bit"), accountId = null)
        assertNull(SelectedReaderHtmlSource.open(message, generation))
    }

    @Test
    fun localReadCompletesWithoutConsumingTheDetachedStream() {
        val data = RecordingInput("html")
        val preparation = SelectedReaderPreparation()
        val message = mock<LocalMessage>()
        val read = InitialRead(generation) {
            preparation.offer(SelectedReaderHtmlSource(owner, data, 4))
            message
        }

        read.run()

        assertSame(message, read.get())
        assertEquals(4, data.available())
        checkNotNull(preparation.take()).use { assertEquals("html", it.readHtml()) }
        assertTrue(data.closed)
    }

    @Test
    fun retiringAnIssuanceClosesUnclaimedAndLateLeases() {
        val oldSelection = SelectedReaderPreparation()
        val nextSelection = SelectedReaderPreparation()
        val pending = RecordingInput("old")
        val late = RecordingInput("late")
        val next = RecordingInput("new")

        oldSelection.offer(SelectedReaderHtmlSource(owner, pending, 3))
        oldSelection.close()
        oldSelection.offer(SelectedReaderHtmlSource(owner, late, 4))
        nextSelection.offer(SelectedReaderHtmlSource(owner, next, 3))

        assertFalse(oldSelection.isCurrent)
        assertTrue(pending.closed)
        assertTrue(late.closed)
        assertNull(oldSelection.take())
        assertFalse(next.closed)
        checkNotNull(nextSelection.take()).use { assertEquals("new", it.readHtml()) }
        assertTrue(next.closed)
    }

    private fun message(source: FileBackedBody, accountId: AccountId? = AccountIdFactory.create()): LocalMessage {
        val localFolder = mock<LocalFolder> { on { databaseId } doReturn 1L }
        return mock {
            on { isSet(Flag.X_DOWNLOADED_FULL) } doReturn true
            on { isMimeType("text/html") } doReturn true
            on { contentType } doReturn "text/html; charset=utf-8"
            on { folder } doReturn localFolder
            on { databaseId } doReturn 2L
            on { this.accountId } doReturn accountId
            on { uid } doReturn "selected"
            on { body } doReturn source
        }
    }

    private class RecordingInput(content: String) : ByteArrayInputStream(content.toByteArray()) {
        var closed = false
        override fun close() {
            closed = true
            super.close()
        }
    }
}
