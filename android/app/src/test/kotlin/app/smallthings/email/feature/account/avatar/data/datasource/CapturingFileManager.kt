package app.smallthings.email.feature.account.avatar.data.datasource

import app.smallthings.email.core.file.DirectoryProvider
import app.smallthings.email.core.file.FileManager
import app.smallthings.email.core.file.FileOperationError
import app.smallthings.email.core.file.MimeType
import app.smallthings.email.core.file.MimeTypeResolver
import app.smallthings.email.core.testing.TestClock
import app.smallthings.email.feature.account.AccountIdFactory
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotEqualTo
import assertk.assertions.isTrue
import com.eygraber.uri.Uri
import com.eygraber.uri.toKmpUri
import java.io.File
import java.io.IOException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.outcome.Outcome
import org.junit.Rule
import org.junit.rules.TemporaryFolder

internal class CapturingFileManager : FileManager {
    var lastCopySource = null as Uri?
    var lastCopyDestination = null as Uri?
    var lastDeleted = null as Uri?
    var lastCreatedDir = null as Uri?

    override suspend fun copy(
        sourceUri: Uri,
        destinationUri: Uri,
    ): Outcome<Unit, FileOperationError> {
        lastCopySource = sourceUri
        lastCopyDestination = destinationUri
        return Outcome.Success(Unit)
    }

    override suspend fun delete(uri: Uri): Outcome<Unit, FileOperationError> {
        lastDeleted = uri
        return Outcome.Success(Unit)
    }

    override suspend fun createDirectories(uri: Uri): Outcome<Unit, FileOperationError> {
        lastCreatedDir = uri
        return Outcome.Success(Unit)
    }
}

internal class FakeDirectoryProvider(
    private val baseDir: Uri,
) : DirectoryProvider {
    override fun getCacheDir() = baseDir.buildUpon().appendPath("cache").build()
    override fun getFilesDir() = baseDir.buildUpon().appendPath("files").build()
}

@OptIn(ExperimentalTime::class)
class LocalAvatarImageDataSourceTest {
    @JvmField
    @Rule
    val folder = TemporaryFolder()

    private lateinit var appDir: File
    private lateinit var avatars: File
    private lateinit var fileManager: RealFileManager
    private lateinit var testSubject: LocalAvatarImageDataSource

    @BeforeTest
    fun setUp() {
        appDir = folder.newFolder("app")
        avatars = File(appDir, "files/account_avatars").apply { mkdirs() }
        fileManager = RealFileManager()
        val directories: DirectoryProvider = FakeDirectoryProvider(appDir.toURI().toString().toKmpUri())
        testSubject = LocalAvatarImageDataSource(
            fileManager,
            directories,
            object : MimeTypeResolver {
                override fun getMimeType(uri: Uri): MimeType = MimeType.JPEG
            },
            TestClock(Instant.fromEpochMilliseconds(1_000)),
        )
    }

    @Test
    fun `update stages unique image without deleting old image or external source`() = runTest {
        val id = AccountIdFactory.create()
        val old = File(avatars, "$id.png").apply { writeText("old avatar") }
        val source = folder.newFile("external.jpg").apply { writeText("new avatar") }

        val first = testSubject.update(id, source.toURI().toString().toKmpUri())
        val second = testSubject.update(id, source.toURI().toString().toKmpUri())

        assertThat(first).isNotEqualTo(second)
        assertThat(File(checkNotNull(first.path)).readText()).isEqualTo("new avatar")
        assertThat(old.readText()).isEqualTo("old avatar")
        assertThat(source.exists()).isTrue()
        assertThat(fileManager.deletedPaths.isEmpty()).isTrue()
    }

    @Test
    fun `failed copy discards only new staging file`() = runTest {
        val id = AccountIdFactory.create()
        val old = File(avatars, "$id.jpg").apply { writeText("old avatar") }
        val source = folder.newFile("external.jpg").apply { writeText("new avatar") }
        fileManager.failCopy = true
        var failed = false

        try {
            testSubject.update(id, source.toURI().toString().toKmpUri())
        } catch (_: IOException) {
            failed = true
        }

        assertThat(failed).isTrue()
        assertThat(old.readText()).isEqualTo("old avatar")
        assertThat(source.exists()).isTrue()
        assertThat(avatars.listFiles()?.map { it.name }).isEqualTo(listOf("$id.jpg"))
    }

    @Test
    fun `cleanup retains referenced version and unrelated account files`() = runTest {
        val id = AccountIdFactory.create()
        val otherId = AccountIdFactory.create()
        val old = File(avatars, "$id.png").apply { writeText("old avatar") }
        val other = File(avatars, "$otherId.jpg").apply { writeText("other avatar") }
        val unrelated = File(avatars, "keep.txt").apply { writeText("unrelated") }
        val source = folder.newFile("external.jpg").apply { writeText("new avatar") }
        val current = testSubject.update(id, source.toURI().toString().toKmpUri())

        testSubject.deleteUnused(id, current)

        assertThat(old.exists()).isFalse()
        assertThat(File(checkNotNull(current.path)).readText()).isEqualTo("new avatar")
        assertThat(other.exists()).isTrue()
        assertThat(unrelated.exists()).isTrue()
        assertThat(source.exists()).isTrue()
    }

    @Test
    fun `account deletion removes both legacy formats and staged versions only for account`() = runTest {
        val id = AccountIdFactory.create()
        val otherId = AccountIdFactory.create()
        File(avatars, "$id.jpg").writeText("jpg")
        File(avatars, "$id.png").writeText("png")
        val other = File(avatars, "$otherId.jpg").apply { writeText("other avatar") }
        val source = folder.newFile("external.jpg").apply { writeText("new avatar") }
        testSubject.update(id, source.toURI().toString().toKmpUri())

        testSubject.delete(id)

        assertThat(avatars.listFiles()?.map { it.name }).isEqualTo(listOf(other.name))
        assertThat(source.exists()).isTrue()
    }

    @Test
    fun `discard refuses external image`() = runTest {
        val id = AccountIdFactory.create()
        val source = folder.newFile("external.jpg").apply { writeText("external") }
        var failed = false

        try {
            testSubject.discard(id, source.toURI().toString().toKmpUri())
        } catch (_: IOException) {
            failed = true
        }

        assertThat(failed).isTrue()
        assertThat(source.readText()).isEqualTo("external")
    }

    class RealFileManager : FileManager {
        var failCopy = false
        val deletedPaths = mutableListOf<Uri>()

        override suspend fun copy(sourceUri: Uri, destinationUri: Uri): Outcome<Unit, FileOperationError> {
            val target = File(checkNotNull(destinationUri.path))
            if (failCopy) {
                target.writeText("partial")
                return Outcome.Failure(FileOperationError.Unknown("disk full"))
            }
            target.writeBytes(File(checkNotNull(sourceUri.path)).readBytes())
            return Outcome.Success(Unit)
        }

        override suspend fun delete(uri: Uri): Outcome<Unit, FileOperationError> {
            deletedPaths += uri
            val target = File(checkNotNull(uri.path))
            if (!target.delete() && target.exists()) return Outcome.Failure(FileOperationError.Unknown("delete failed"))
            return Outcome.Success(Unit)
        }

        override suspend fun createDirectories(uri: Uri): Outcome<Unit, FileOperationError> {
            val directory = File(checkNotNull(uri.path))
            if (!directory.mkdirs() && !directory.isDirectory) {
                return Outcome.Failure(FileOperationError.Unknown("mkdir failed"))
            }
            return Outcome.Success(Unit)
        }
    }
}
