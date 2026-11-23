package app.smallthings.email.core.file.command

import com.eygraber.uri.Uri
import com.eygraber.uri.toKmpUri
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.file.FileOperationError
import app.smallthings.email.core.file.FileSystemManager
import app.smallthings.email.core.file.WriteMode

class CopyCommandOwnershipTest {
    private val sourceUri = "mem://source".toKmpUri()
    private val destinationUri = "mem://destination".toKmpUri()
    private val command = CopyCommand(sourceUri, destinationUri)

    @Test
    fun `unavailable source never opens or closes destination`() = runTest {
        val sink = TrackingSink()
        val fs = TrackingFileSystem(source = null, sink = sink)

        val result = command(fs)

        assertTrue(result is Outcome.Failure && result.error is FileOperationError.Unavailable)
        assertEquals(0, fs.sinkOpenCount)
        assertEquals(0, sink.closeCount)
    }

    @Test
    fun `unavailable destination closes acquired source exactly once`() = runTest {
        val source = TrackingSource()
        val fs = TrackingFileSystem(source = source, sink = null)

        val result = command(fs)

        assertTrue(result is Outcome.Failure && result.error is FileOperationError.Unavailable)
        assertEquals(1, fs.sinkOpenCount)
        assertEquals(1, source.closeCount)
    }

    @Test
    fun `throwing destination open closes source and preserves opening error`() = runTest {
        val source = TrackingSource()
        val failure = IOException("Destination denied")
        val fs = TrackingFileSystem(source, null).apply { openingFailure = failure }

        val thrown = assertFailsWith<IOException> { command(fs) }

        assertSame(failure, thrown)
        assertEquals(1, source.closeCount)
    }

    @Test
    fun `successful copy closes each acquired handle exactly once`() = runTest {
        val source = TrackingSource()
        val sink = TrackingSink()

        val result = command(TrackingFileSystem(source, sink))

        assertTrue(result is Outcome.Success)
        assertEquals(1, source.closeCount)
        assertEquals(1, sink.closeCount)
    }

    @Test
    fun `read failure retains read error and closes both handles once`() = runTest {
        val source = TrackingSource().apply { readFailure = IOException("Read failed") }
        val sink = TrackingSink()

        val result = command(TrackingFileSystem(source, sink))

        assertTrue(result is Outcome.Failure && result.error is FileOperationError.ReadFailed)
        assertEquals(1, source.closeCount)
        assertEquals(1, sink.closeCount)
    }

    @Test
    fun `write failure retains write error and closes both handles once`() = runTest {
        val source = TrackingSource()
        val sink = TrackingSink().apply { writeFailure = IOException("Write failed") }

        val result = command(TrackingFileSystem(source, sink))

        assertTrue(result is Outcome.Failure && result.error is FileOperationError.WriteFailed)
        assertEquals(1, source.closeCount)
        assertEquals(1, sink.closeCount)
    }

    @Test
    fun `flush failure remains observable even when source close also fails`() = runTest {
        val source = TrackingSource().apply { closeFailure = IOException("Close failed") }
        val sink = TrackingSink().apply { flushFailure = IOException("Flush failed") }

        val result = command(TrackingFileSystem(source, sink))

        assertTrue(result is Outcome.Failure && result.error is FileOperationError.WriteFailed)
        assertEquals(1, source.closeCount)
        assertEquals(1, sink.closeCount)
    }

    @Test
    fun `source close failure does not hide copy result or skip sink close`() = runTest {
        val source = TrackingSource().apply { closeFailure = IOException("Close failed") }
        val sink = TrackingSink()

        val result = command(TrackingFileSystem(source, sink))

        assertTrue(result is Outcome.Success)
        assertEquals(1, source.closeCount)
        assertEquals(1, sink.closeCount)
    }

    private class TrackingFileSystem(
        private val source: RawSource?,
        private val sink: RawSink?,
    ) : FileSystemManager {
        var sinkOpenCount = 0
        var openingFailure: IOException? = null

        override fun openSource(uri: Uri): RawSource? = source

        override fun openSink(uri: Uri, mode: WriteMode): RawSink? {
            sinkOpenCount++
            openingFailure?.let { throw it }
            return sink
        }

        override fun delete(uri: Uri) = error("Deletion is not part of copying")

        override fun createDirectories(uri: Uri) = error("Directory creation is not part of copying")
    }

    private class TrackingSource : RawSource {
        private val content = Buffer().apply { write("image bytes".encodeToByteArray()) }
        var closeCount = 0
        var readFailure: IOException? = null
        var closeFailure: IOException? = null

        override fun readAtMostTo(sink: Buffer, byteCount: Long): Long {
            readFailure?.let { throw it }
            return content.readAtMostTo(sink, byteCount)
        }

        override fun close() {
            closeCount++
            closeFailure?.let { throw it }
        }
    }

    private class TrackingSink : RawSink {
        private val content = Buffer()
        var closeCount = 0
        var writeFailure: IOException? = null
        var flushFailure: IOException? = null

        override fun write(source: Buffer, byteCount: Long) {
            writeFailure?.let { throw it }
            content.write(source, byteCount)
        }

        override fun flush() {
            flushFailure?.let { throw it }
        }

        override fun close() {
            closeCount++
        }
    }
}
