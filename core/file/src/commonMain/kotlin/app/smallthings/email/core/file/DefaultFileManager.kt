package app.smallthings.email.core.file

import com.eygraber.uri.Uri
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.file.command.CopyCommand
import app.smallthings.email.core.file.command.CreateDirectoriesCommand
import app.smallthings.email.core.file.command.DeleteCommand

/**
 * Default implementation that delegates to internal commands.
 */
class DefaultFileManager(
    private val fileSystem: FileSystemManager,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : FileManager {
    override suspend fun copy(sourceUri: Uri, destinationUri: Uri): Outcome<Unit, FileOperationError> =
        withContext(ioDispatcher) { CopyCommand(sourceUri, destinationUri).invoke(fileSystem) }

    override suspend fun delete(uri: Uri): Outcome<Unit, FileOperationError> =
        withContext(ioDispatcher) { DeleteCommand(uri).invoke(fileSystem) }

    override suspend fun createDirectories(uri: Uri): Outcome<Unit, FileOperationError> =
        withContext(ioDispatcher) { CreateDirectoriesCommand(uri).invoke(fileSystem) }
}
