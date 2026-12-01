package app.smallthings.email.core.file.command

import net.thunderbird.components.core.outcome.Outcome
import app.smallthings.email.core.file.FileOperationError
import app.smallthings.email.core.file.FileSystemManager

/**
 * A command that performs a file operation using the provided [FileSystemManager].
 *
 * @param T The type of the result produced by the command.
 */
internal fun interface FileCommand<T> {
    suspend operator fun invoke(fs: FileSystemManager): Outcome<T, FileOperationError>
}
