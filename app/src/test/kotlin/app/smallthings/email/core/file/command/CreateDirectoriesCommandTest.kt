package app.smallthings.email.core.file.command

import app.smallthings.email.core.file.FakeFileSystemManager
import app.smallthings.email.core.file.FileOperationError
import assertk.assertThat
import assertk.assertions.isEqualTo
import com.eygraber.uri.toKmpUri
import kotlin.test.Test
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.outcome.Outcome

class CreateDirectoriesCommandTest {

    private val fs = FakeFileSystemManager()
    private val dirUri = "mem://some/dir".toKmpUri()

    @Test
    fun `execute should return success when directories are created`() = runTest {
        // Arrange
        val cmd = CreateDirectoriesCommand(dirUri)

        // Act
        val result = cmd(fs)

        // Assert
        assertThat(result.isSuccess).isEqualTo(true)
    }

    @Test
    fun `execute should map IOException to FileOperationError Unavailable`() = runTest {
        // Arrange
        fs.nextCreateDirectoriesThrowsIOException = true
        val cmd = CreateDirectoriesCommand(dirUri)

        // Act
        val result = cmd(fs)

        // Assert
        assertThat(result is Outcome.Failure<FileOperationError>).isEqualTo(true)
        val failure = result as Outcome.Failure<FileOperationError>
        assertThat(failure.error is FileOperationError.Unavailable).isEqualTo(true)
    }
}

class DeleteCommandTest {

    private val fs = FakeFileSystemManager()
    private val targetUri = "mem://target".toKmpUri()

    @Test
    fun `execute should delete existing file and return success`() = runTest {
        // Arrange
        fs.put("mem://target", "content".encodeToByteArray())
        val cmd = DeleteCommand(targetUri)

        // Act
        val result = cmd(fs)

        // Assert
        assertThat(result.isSuccess).isEqualTo(true)
        assertThat(fs.get("mem://target") == null).isEqualTo(true)
    }

    @Test
    fun `execute should succeed when file does not exist`() = runTest {
        // Arrange - no file preloaded
        val cmd = DeleteCommand(targetUri)

        // Act
        val result = cmd(fs)

        // Assert
        assertThat(result.isSuccess).isEqualTo(true)
    }

    @Test
    fun `execute should map IOException to Outcome_Failure_Unavailable`() = runTest {
        // Arrange
        fs.put("mem://target", "content".encodeToByteArray())
        fs.nextDeleteThrowsIOException = true
        val cmd = DeleteCommand(targetUri)

        // Act
        val result = cmd(fs)

        // Assert
        assertThat(result is Outcome.Failure<FileOperationError>).isEqualTo(true)
        val failure = result as Outcome.Failure<FileOperationError>
        assertThat(failure.error is FileOperationError.Unavailable).isEqualTo(true)
    }
}
