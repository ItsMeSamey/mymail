package app.smallthings.email.core.file.command

import assertk.assertThat
import assertk.assertions.isEqualTo
import com.eygraber.uri.toKmpUri
import kotlin.test.Test
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.file.FakeFileSystemManager
import app.smallthings.email.core.file.FileOperationError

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
