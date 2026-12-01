package app.smallthings.email.legacy.provider

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import app.smallthings.email.legacy.LegacyMailRobolectricTest
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class AttachmentTempFileProviderTest : LegacyMailRobolectricTest() {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun interruptedReadClosesSourceAndLeavesNoVisibleFileForRetry() {
        val context = mock<Context>()
        val resolver = mock<ContentResolver>()
        val source = Uri.parse("content://synthetic-attachment/12")
        val expected = byteArrayOf(1, 2, 3, 4)
        var firstRead = true
        var closed = false
        val interrupted = object : InputStream() {
            override fun read() = error("Fixture expects buffered reads")

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (!firstRead) throw IOException("Synthetic read failure")
                assertFalse(folder.root.list()!!.any { it.startsWith("complete-") })
                firstRead = false
                buffer[offset] = expected[0]
                return 1
            }

            override fun close() {
                closed = true
            }
        }
        whenever(context.contentResolver).thenReturn(resolver)
        whenever(resolver.openInputStream(source)).thenReturn(interrupted, ByteArrayInputStream(expected))

        assertThrows(IOException::class.java) {
            AttachmentTempFileProvider.stageAttachmentCopy(context, source, folder.root)
        }
        assertTrue(closed)
        assertEquals(0, folder.root.list()!!.size)

        val copy = AttachmentTempFileProvider.stageAttachmentCopy(context, source, folder.root)
        assertArrayEquals(expected, copy.readBytes())
    }

    @Test
    fun samePartUriWithChangedBytesCreatesIndependentViewSnapshot() {
        val context = mock<Context>()
        val resolver = mock<ContentResolver>()
        val source = Uri.parse("content://synthetic-attachment/12")
        val initial = byteArrayOf(1)
        val replacement = byteArrayOf(2)
        whenever(context.contentResolver).thenReturn(resolver)
        whenever(resolver.openInputStream(source))
            .thenReturn(ByteArrayInputStream(initial), ByteArrayInputStream(replacement))

        val before = AttachmentTempFileProvider.stageAttachmentCopy(context, source, folder.root)
        val after = AttachmentTempFileProvider.stageAttachmentCopy(context, source, folder.root)

        assertNotEquals(before, after)
        assertArrayEquals(initial, before.readBytes())
        assertArrayEquals(replacement, after.readBytes())
    }
}
