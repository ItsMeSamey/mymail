package app.smallthings.email.core.file

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import assertk.fail
import com.eygraber.uri.Uri
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.Paths
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import kotlinx.io.asSink
import kotlinx.io.asSource
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AndroidMimeTypeResolverTest {

    @Test
    fun `should return correct mime type for content uri without extension`() {
        // Arrange
        val imageUri = Uri.parse("content://com.android.providers.media.documents/document/image:12345")
        val types = mapOf(
            imageUri to "image/jpeg",
        )
        val testSubject = AndroidMimeTypeResolver(types::get)

        // Act
        val result = testSubject.getMimeType(imageUri)

        // Assert
        assertThat(result).isEqualTo(MimeType.JPEG)
    }

    @Test
    fun `should return correct mime type for file uri with extension`() {
        // Arrange
        val fileUri = Uri.parse("file:///storage/emulated/0/Download/document.pdf")
        val types = mapOf(
            fileUri to "application/pdf",
        )
        val testSubject = AndroidMimeTypeResolver(types::get)

        // Act
        val result = testSubject.getMimeType(fileUri)

        // Assert
        assertThat(result).isEqualTo(MimeType.PDF)
    }

    @Test
    fun `should return correct mime type for known types`() {
        // Arrange
        val jpgUri = Uri.parse("content://com.example.images/photo.jpg")
        val jpegUri = Uri.parse("content://com.example.images/photo.jpeg")
        val pngUri = Uri.parse("content://com.example.images/image.png")
        val pdfUri = Uri.parse("content://com.example.documents/doc.pdf")

        val types = mapOf(
            jpgUri to "image/jpeg",
            jpegUri to "image/jpeg",
            pngUri to "image/png",
            pdfUri to "application/pdf",
        )
        val testSubject = AndroidMimeTypeResolver(types::get)

        // Act & Assert
        assertThat(testSubject.getMimeType(jpgUri)).isEqualTo(MimeType.JPEG)
        assertThat(testSubject.getMimeType(jpegUri)).isEqualTo(MimeType.JPEG)
        assertThat(testSubject.getMimeType(pngUri)).isEqualTo(MimeType.PNG)
        assertThat(testSubject.getMimeType(pdfUri)).isEqualTo(MimeType.PDF)
    }

    @Test
    fun `the selected document type wins over its filename`() {
        val misleading = Uri.parse("content://com.example.images/photo.jpg")
        var reads = 0
        val resolver = AndroidMimeTypeResolver { uri ->
            assertThat(uri).isEqualTo(misleading)
            reads++
            if (reads == 1) "application/pdf" else "image/svg+xml"
        }
        assertThat(resolver.getMimeType(misleading)).isEqualTo(MimeType.PDF)
        assertThat(resolver.getMimeType(misleading)).isNull()
        assertThat(reads).isEqualTo(2)
    }

    @Test
    fun `should return null for unknown mime type`() {
        // Arrange
        val testSubject = AndroidMimeTypeResolver { null }
        val uri = Uri.parse("content://com.example.unknown/file.unknown")

        // Act
        val result = testSubject.getMimeType(uri)

        // Assert
        assertThat(result).isNull()
    }
}

/**
 * JVM implementation of [FileSystemManager] using java.io streams.
 */
class JvmFileSystemManager : FileSystemManager {
    override fun openSink(uri: Uri, mode: WriteMode): RawSink? {
        // Only support simple file paths for JVM implementation
        return try {
            val file = File(URI.create(uri.toString()))
            // create parent directories if necessary
            file.parentFile?.mkdirs()
            val append = when (mode) {
                WriteMode.Truncate -> false
                WriteMode.Append -> true
            }
            FileOutputStream(file, append).asSink()
        } catch (_: Throwable) {
            null
        }
    }

    override fun openSource(uri: Uri): RawSource? {
        return try {
            val file = File(URI.create(uri.toString()))
            FileInputStream(file).asSource()
        } catch (_: Throwable) {
            null
        }
    }

    override fun delete(uri: Uri) {
        try {
            val file = File(URI.create(uri.toString()))
            if (!file.delete() && file.exists()) {
                throw IOException("Unable to delete file at: $uri")
            }
        } catch (error: IOException) {
            throw IOException("Unable to delete file at: $uri", error)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    override fun createDirectories(uri: Uri) {
        try {
            val file = File(URI.create(uri.toString()))
            if (!file.isDirectory && !file.mkdirs() && !file.isDirectory) {
                throw IOException("Unable to create directories at: $uri")
            }
        } catch (error: Exception) {
            throw IOException("Unable to create directories at: $uri", error)
        }
    }
}

class JvmFileSystemManagerTest {

    private val testSubject = JvmFileSystemManager()

    @JvmField
    @Rule
    val folder = TemporaryFolder()

    @Test
    fun `createDirectories rejects an existing regular file`() {
        val file = folder.newFile("regular-file")
        val uri = Uri.parse(file.toURI().toString())

        assertFailure { testSubject.createDirectories(uri) }.isInstanceOf<IOException>()
        assertThat(file.isFile).isEqualTo(true)
    }

    @Test
    fun `openSink and openSource should write and read file content roundtrip`() {
        // Arrange
        val tempFile: File = folder.newFile("tb-file-fs-test.txt")
        val testText = "Hello Email!"
        val uri = Uri.parse(tempFile.toURI().toString())
        val sink = checkNotNull(testSubject.openSink(uri))

        // Act
        val writeBuffer = Buffer().apply { write(testText.encodeToByteArray()) }
        sink.write(writeBuffer, writeBuffer.size)
        sink.flush()
        sink.close()

        val source = checkNotNull(testSubject.openSource(uri))
        val readBuffer = Buffer()
        source.readAtMostTo(readBuffer, 1024)
        val bytes = ByteArray(readBuffer.size.toInt())
        for (i in bytes.indices) {
            bytes[i] = readBuffer.readByte()
        }
        val result = bytes.decodeToString()
        source.close()

        // Assert
        assertThat(result).isEqualTo(testText)
    }

    @Test
    fun `openSink with Append should append to existing content`() {
        // Arrange
        val tempFile: File = folder.newFile("tb-file-fs-append.txt")
        val uri = Uri.parse(tempFile.toURI().toString())
        val initial = "Hello"
        val extra = " World"

        // Write initial content (truncate by default)
        run {
            val sink = checkNotNull(testSubject.openSink(uri))
            val buf = Buffer().apply { write(initial.encodeToByteArray()) }
            sink.write(buf, buf.size)
            sink.flush()
            sink.close()
        }

        // Append extra content
        run {
            val sink = checkNotNull(testSubject.openSink(uri, WriteMode.Append))
            val buf = Buffer().apply { write(extra.encodeToByteArray()) }
            sink.write(buf, buf.size)
            sink.flush()
            sink.close()
        }

        // Read back
        val source = checkNotNull(testSubject.openSource(uri))
        val readBuffer = Buffer()
        source.readAtMostTo(readBuffer, 1024)
        val bytes = ByteArray(readBuffer.size.toInt())
        repeat(bytes.size) { i -> bytes[i] = readBuffer.readByte() }
        val result = bytes.decodeToString()
        source.close()

        // Assert
        assertThat(result).isEqualTo(initial + extra)
    }

    @Test
    fun `openSink with Truncate should overwrite existing content`() {
        // Arrange
        val tempFile: File = folder.newFile("tb-file-fs-truncate.txt")
        val uri = Uri.parse(tempFile.toURI().toString())
        val first = "First"
        val second = "Second"

        // Write first content
        run {
            val sink = checkNotNull(testSubject.openSink(uri, WriteMode.Truncate))
            val buf = Buffer().apply { write(first.encodeToByteArray()) }
            sink.write(buf, buf.size)
            sink.flush()
            sink.close()
        }

        // Overwrite with second content
        run {
            val sink = checkNotNull(testSubject.openSink(uri, WriteMode.Truncate))
            val buf = Buffer().apply { write(second.encodeToByteArray()) }
            sink.write(buf, buf.size)
            sink.flush()
            sink.close()
        }

        // Read back
        val source = checkNotNull(testSubject.openSource(uri))
        val readBuffer = Buffer()
        source.readAtMostTo(readBuffer, 1024)
        val bytes = ByteArray(readBuffer.size.toInt())
        repeat(bytes.size) { i -> bytes[i] = readBuffer.readByte() }
        val result = bytes.decodeToString()
        source.close()

        // Assert
        assertThat(result).isEqualTo(second)
    }

    @Test
    fun `delete on existing file should succeed and remove file`() {
        // Arrange
        val tempFile: File = folder.newFile("tb-file-fs-test-jvm-delete.txt")
        val uri = Uri.parse(tempFile.toURI().toString())
        // Ensure file has some content
        run {
            val sink = checkNotNull(testSubject.openSink(uri))
            val buf = Buffer().apply { write("x".encodeToByteArray()) }
            sink.write(buf, buf.size)
            sink.flush()
            sink.close()
        }

        // Act
        testSubject.delete(uri)

        // Assert: file should no longer exist on disk
        assertThat(tempFile.exists()).isEqualTo(false)
    }

    @Test
    fun `delete non existing file should not throw`() {
        // Arrange
        val tempFile: File = folder.newFile("tb-file-fs-test-jvm-delete-missing.txt")
        val uri = Uri.parse(tempFile.toURI().toString())
        // Ensure the file is missing
        check(tempFile.delete())

        // Act + Assert: should not throw even if file is missing
        try {
            testSubject.delete(uri)
        } catch (e: Exception) {
            fail("Deletion of non-existing file threw an exception: $e")
        }
    }
}

class JvmMimeTypeResolver : MimeTypeResolver {

    override fun getMimeType(uri: Uri): MimeType? {
        return try {
            getMimeTypeFromContentType(uri)
        } catch (_: Exception) {
            getMimeTypeFromExtension(uri)
        }
    }

    private fun getMimeTypeFromContentType(uri: Uri): MimeType? {
        val path = Paths.get(URI.create(uri.toString()))
        val extension = Files.probeContentType(path)
        return when (extension) {
            "image/jpeg" -> MimeType.JPEG
            "image/png" -> MimeType.PNG
            "application/pdf" -> MimeType.PDF
            else -> null
        }
    }

    private fun getMimeTypeFromExtension(uri: Uri): MimeType? {
        val path = uri.path ?: uri.toString()
        val extension = File(path).extension.lowercase()
        return when (extension) {
            "jpeg", "jpg" -> MimeType.JPEG
            "png" -> MimeType.PNG
            "pdf" -> MimeType.PDF
            else -> null
        }
    }
}

class JvmMimeTypeResolverTest {

    private val testSubject = JvmMimeTypeResolver()

    @Test
    fun `should resolve jpeg from content uri extension`() {
        val uri = Uri.parse("content://com.example/images/photo.jpg")
        assertThat(testSubject.getMimeType(uri)).isEqualTo(MimeType.JPEG)
    }

    @Test
    fun `should resolve png from content uri extension`() {
        val uri = Uri.parse("content://com.example/images/image.png")
        assertThat(testSubject.getMimeType(uri)).isEqualTo(MimeType.PNG)
    }

    @Test
    fun `should resolve pdf from content uri extension`() {
        val uri = Uri.parse("content://com.example/docs/file.pdf")
        assertThat(testSubject.getMimeType(uri)).isEqualTo(MimeType.PDF)
    }

    @Test
    fun `should return null for unknown extension`() {
        val uri = Uri.parse("content://com.example/files/file.unknownext")
        assertThat(testSubject.getMimeType(uri)).isNull()
    }
}
