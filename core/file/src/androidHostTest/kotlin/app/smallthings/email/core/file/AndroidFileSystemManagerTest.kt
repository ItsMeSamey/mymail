package app.smallthings.email.core.file

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import com.eygraber.uri.toKmpUri
import kotlinx.io.Buffer
import kotlinx.io.IOException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@SQLiteMode(SQLiteMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class AndroidFileSystemManagerTest {

    private val appContext: Context = RuntimeEnvironment.getApplication()

    private val testSubject = AndroidFileSystemManager(appContext.contentResolver)

    @JvmField
    @Rule
    val folder = TemporaryFolder()

    @Test
    fun `createDirectories rejects an existing regular file`() {
        val file = folder.newFile("regular-file")
        val uri = Uri.fromFile(file).toKmpUri()

        assertFailure { testSubject.createDirectories(uri) }.isInstanceOf<IOException>()
        assertThat(file.isFile).isEqualTo(true)
    }

    @Test
    fun `openSink and openSource should write and read file content as roundtrip`() {
        // Arrange
        val tempFile = folder.newFile("tb-file-fs-test-android.txt")
        val uri: Uri = Uri.fromFile(tempFile)
        val testText = "Hello Email Android!"

        // Act
        val sink = checkNotNull(testSubject.openSink(uri.toKmpUri()))
        val writeBuffer = Buffer().apply { write(testText.encodeToByteArray()) }
        sink.write(writeBuffer, writeBuffer.size)
        sink.flush()
        sink.close()

        val source = checkNotNull(testSubject.openSource(uri.toKmpUri()))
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
        val tempFile = folder.newFile("tb-file-fs-test-android-append.txt")
        val uri: Uri = Uri.fromFile(tempFile)
        val initial = "Hello"
        val extra = " Android"

        // Act

        // Write initial content (truncate by default)
        run {
            val sink = checkNotNull(testSubject.openSink(uri.toKmpUri()))
            val buf = Buffer().apply { write(initial.encodeToByteArray()) }
            sink.write(buf, buf.size)
            sink.flush()
            sink.close()
        }

        // Append extra content
        run {
            val sink = checkNotNull(testSubject.openSink(uri.toKmpUri(), WriteMode.Append))
            val buf = Buffer().apply { write(extra.encodeToByteArray()) }
            sink.write(buf, buf.size)
            sink.flush()
            sink.close()
        }

        // Read back
        val source = checkNotNull(testSubject.openSource(uri.toKmpUri()))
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
        val tempFile = folder.newFile("tb-file-fs-test-android-truncate.txt")
        val uri: Uri = Uri.fromFile(tempFile)
        val first = "First"
        val second = "Second"

        // Write first content
        run {
            val sink = checkNotNull(testSubject.openSink(uri.toKmpUri(), WriteMode.Truncate))
            val buf = Buffer().apply { write(first.encodeToByteArray()) }
            sink.write(buf, buf.size)
            sink.flush()
            sink.close()
        }

        // Act

        // Overwrite with second content
        run {
            val sink = checkNotNull(testSubject.openSink(uri.toKmpUri(), WriteMode.Truncate))
            val buf = Buffer().apply { write(second.encodeToByteArray()) }
            sink.write(buf, buf.size)
            sink.flush()
            sink.close()
        }

        // Read back
        val source = checkNotNull(testSubject.openSource(uri.toKmpUri()))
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
    fun `delete removes existing file`() {
        val file = folder.newFile("avatar.png")
        val uri = Uri.fromFile(file).toKmpUri()

        testSubject.delete(uri)

        assertThat(file.exists()).isFalse()
    }

    @Test
    fun `delete removes versioned encoded file path without deleting sibling`() {
        val file = folder.newFile("avatar + #%.png")
        val sibling = folder.newFile("avatar.jpg")
        val uri = Uri.fromFile(file).buildUpon().appendQueryParameter("v", "123").build()

        testSubject.delete(uri.toKmpUri())

        assertThat(file.exists()).isFalse()
        assertThat(sibling.exists()).isTrue()
    }

    @Test
    fun `delete missing file is idempotent`() {
        val file = folder.newFile("missing-avatar.png")
        check(file.delete())

        testSubject.delete(Uri.fromFile(file).toKmpUri())

        assertThat(file.exists()).isFalse()
    }

    @Test
    fun `delete failing file operation reports failure without removing children`() {
        val directory = folder.newFolder("nonempty")
        val child = directory.resolve("avatar.png").apply { writeText("avatar") }

        assertFailure {
            testSubject.delete(Uri.fromFile(directory).toKmpUri())
        }.isInstanceOf<IOException>()
        assertThat(child.exists()).isTrue()
    }

    @Test
    fun `delete content URI delegates to its provider`() {
        val provider = DeleteTrackingProvider()
        ShadowContentResolver.registerProviderInternal("avatar-test", provider)
        val uri = Uri.parse("content://avatar-test/avatar/7")

        testSubject.delete(uri.toKmpUri())

        assertThat(provider.deletedUri).isEqualTo(uri)
    }

    @Test
    fun `delete missing content URI is idempotent`() {
        val provider = DeleteTrackingProvider().apply { rowsDeleted = 0 }
        ShadowContentResolver.registerProviderInternal("avatar-test", provider)
        val uri = Uri.parse("content://avatar-test/avatar/missing")

        testSubject.delete(uri.toKmpUri())

        assertThat(provider.deletedUri).isEqualTo(uri)
    }

    @Test
    fun `delete provider failure reports IOException`() {
        val provider = DeleteTrackingProvider().apply { rowsDeleted = -1 }
        ShadowContentResolver.registerProviderInternal("avatar-test", provider)

        assertFailure {
            testSubject.delete(Uri.parse("content://avatar-test/avatar/7").toKmpUri())
        }.isInstanceOf<IOException>()
    }

    private class DeleteTrackingProvider : ContentProvider() {
        var deletedUri: Uri? = null
        var rowsDeleted = 1

        override fun onCreate(): Boolean = true

        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            deletedUri = uri
            return rowsDeleted
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = null

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }
}
