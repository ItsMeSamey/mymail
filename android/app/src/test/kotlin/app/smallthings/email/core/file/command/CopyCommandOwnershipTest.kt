package app.smallthings.email.core.file.command

import app.smallthings.email.core.file.FakeFileSystemManager
import app.smallthings.email.core.file.FileOperationError
import app.smallthings.email.core.file.FileSystemManager
import app.smallthings.email.core.file.WriteMode
import assertk.assertThat
import assertk.assertions.isEqualTo
import com.eygraber.uri.Uri
import com.eygraber.uri.toKmpUri
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import net.thunderbird.components.core.outcome.Outcome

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

        val result = command(fs)

        assertTrue(result is Outcome.Failure)
        assertEquals(destinationUri, assertIs<FileOperationError.Unavailable>(result.error).uri)
        assertSame(failure, result.cause)
        assertEquals(1, source.closeCount)
    }

    @Test
    fun `throwing source open reports the source and never opens destination`() = runTest {
        val failure = IllegalArgumentException("Invalid source")
        val fs = TrackingFileSystem(null, TrackingSink()).apply { sourceOpeningFailure = failure }

        val result = command(fs)

        assertTrue(result is Outcome.Failure)
        assertEquals(sourceUri, assertIs<FileOperationError.Unavailable>(result.error).uri)
        assertSame(failure, result.cause)
        assertEquals(0, fs.sinkOpenCount)
    }

    @Test
    fun `cancellation after a write closes both handles without a flush`() = runTest {
        val source = TrackingSource()
        val sink = TrackingSink().apply { closeFailure = IOException("Destination close failed") }
        val copy = launch(start = CoroutineStart.LAZY) { command(TrackingFileSystem(source, sink)) }
        sink.afterWrite = { copy.cancel() }
        copy.start()
        copy.join()

        assertTrue(copy.isCancelled)
        assertEquals(1, source.closeCount)
        assertEquals(1, sink.closeCount)
        assertEquals(0, sink.flushCount)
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
    fun `sink close failure after copy reports a destination write failure`() = runTest {
        val source = TrackingSource()
        val failure = IOException("Destination close failed")
        val sink = TrackingSink().apply { closeFailure = failure }

        val result = command(TrackingFileSystem(source, sink))

        assertTrue(result is Outcome.Failure)
        assertEquals(destinationUri, assertIs<FileOperationError.WriteFailed>(result.error).uri)
        assertSame(failure, result.cause)
        assertEquals(1, sink.flushCount)
        assertEquals(1, source.closeCount)
        assertEquals(1, sink.closeCount)
    }

    @Test
    fun `sink close failure does not replace a primary read failure`() = runTest {
        val failure = IOException("Read failed")
        val source = TrackingSource().apply { readFailure = failure }
        val sink = TrackingSink().apply { closeFailure = IOException("Destination close failed") }

        val result = command(TrackingFileSystem(source, sink))

        assertTrue(result is Outcome.Failure && result.error is FileOperationError.ReadFailed)
        assertSame(failure, result.cause)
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
        var sourceOpeningFailure: IllegalArgumentException? = null

        override fun openSource(uri: Uri): RawSource? {
            sourceOpeningFailure?.let { throw it }
            return source
        }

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
        var closeFailure: IOException? = null
        var flushCount = 0
        var afterWrite: (() -> Unit)? = null

        override fun write(source: Buffer, byteCount: Long) {
            writeFailure?.let { throw it }
            content.write(source, byteCount)
            afterWrite?.invoke()
        }

        override fun flush() {
            flushCount++
            flushFailure?.let { throw it }
        }

        override fun close() {
            closeCount++
            closeFailure?.let { throw it }
        }
    }
}

class CopyCommandTest {

    private val fs = FakeFileSystemManager()
    private val testSubject = CopyCommand(
        sourceUri = "mem://source".toKmpUri(),
        destinationUri = "mem://dest".toKmpUri(),
    )

    @Test
    fun `execute should copy bytes from source to destination`() = runTest {
        // Arrange
        val content = "Email common copy test".encodeToByteArray()
        fs.put("mem://source", content)

        // Act
        val result = testSubject(fs)

        // Assert
        assertThat(result.isSuccess).isEqualTo(true)
        assertThat(fs.get("mem://dest")?.decodeToString()).isEqualTo("Email common copy test")
    }

    @Test
    fun `execute should fail when source cannot be opened`() = runTest {
        // Arrange - no source preloaded

        // Act
        val result = testSubject(fs)

        // Assert
        assertThat(result is Outcome.Failure<FileOperationError>).isEqualTo(true)
    }
}
