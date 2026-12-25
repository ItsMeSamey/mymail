package app.smallthings.email.core.file.command

import app.smallthings.email.core.file.FileOperationError
import app.smallthings.email.core.file.FileSystemManager
import app.smallthings.email.core.file.WriteMode
import com.eygraber.uri.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import kotlinx.io.files.FileNotFoundException
import net.thunderbird.components.core.outcome.Outcome

/**
 * Copies data from [sourceUri] to [destinationUri] using buffered I/O.
 */
internal class CopyCommand(
    private val sourceUri: Uri,
    private val destinationUri: Uri,
) : FileCommand<Unit> {
    override suspend fun invoke(fs: FileSystemManager): Outcome<Unit, FileOperationError> {
        val source = try {
            fs.openSource(sourceUri)
        } catch (error: Exception) {
            return openFailure(sourceUri, error)
        } ?: return Outcome.Failure(
                FileOperationError.Unavailable(sourceUri, "Unable to open source: $sourceUri"),
            )
        var sink: RawSink? = null
        var sinkCloseFailure: Exception? = null
        val outcome = try {
            currentCoroutineContext().ensureActive()
            val openedSink = try {
                fs.openSink(destinationUri, WriteMode.Truncate)
            } catch (error: Exception) {
                return openFailure(destinationUri, error)
            }
            sink = openedSink
            if (openedSink == null) {
                Outcome.Failure(
                    FileOperationError.Unavailable(destinationUri, "Unable to open destination: $destinationUri"),
                )
            } else {
                copy(source, openedSink)
            }
        } finally {
            try {
                // Closing a fully read source cannot affect the bytes written to the destination.
                source.close()
            } catch (_: Exception) {
            } finally {
                try {
                    sink?.close()
                } catch (error: Exception) {
                    sinkCloseFailure = error
                }
            }
        }
        if (outcome is Outcome.Failure) return outcome
        currentCoroutineContext().ensureActive()
        val closeError = sinkCloseFailure ?: return outcome
        if (closeError is CancellationException) throw closeError
        return Outcome.Failure(
            FileOperationError.WriteFailed(destinationUri, "Unable to finish writing destination"),
            cause = closeError,
        )
    }

    private fun openFailure(uri: Uri, error: Exception): Outcome<Unit, FileOperationError> {
        if (error !is IOException && error !is IllegalArgumentException) throw error
        return Outcome.Failure(FileOperationError.Unavailable(uri, error.message), cause = error)
    }

    private suspend fun copy(source: RawSource, sink: RawSink): Outcome<Unit, FileOperationError> {
        val buffer = Buffer()

        return try {
            copyToSink(source, sink, buffer)
            flushSink(sink)
            Outcome.Success(Unit)
        } catch (e: FileOperationException) {
            Outcome.Failure(e.error, cause = e.cause)
        } catch (e: IOException) {
            Outcome.Failure(FileOperationError.Unknown(e.message), cause = e)
        }
    }

    private suspend fun copyToSink(source: RawSource, sink: RawSink, buffer: Buffer) {
        val context = currentCoroutineContext()
        while (true) {
            context.ensureActive()
            val read = try {
                source.readAtMostTo(buffer, BUFFER_SIZE)
            } catch (e: IOException) {
                throw FileOperationException(FileOperationError.ReadFailed(sourceUri, e.message), e)
            }

            context.ensureActive()
            if (read <= 0L) break

            try {
                sink.write(buffer, read)
            } catch (e: IOException) {
                throw FileOperationException(FileOperationError.WriteFailed(destinationUri, e.message), e)
            }
        }
    }

    private fun flushSink(sink: RawSink) {
        try {
            sink.flush()
        } catch (e: IOException) {
            throw FileOperationException(FileOperationError.WriteFailed(destinationUri, e.message), e)
        }
    }

    private class FileOperationException(
        val error: FileOperationError,
        override val cause: Throwable?,
    ) : Exception(error.toString(), cause)

    private companion object {
        const val BUFFER_SIZE = 8_192L
    }
}

/**
 * Creates the directory at [dirUri], including any missing parent directories.
 */
internal class CreateDirectoriesCommand(
    private val dirUri: Uri,
) : FileCommand<Unit> {
    override suspend fun invoke(fs: FileSystemManager): Outcome<Unit, FileOperationError> {
        return try {
            fs.createDirectories(dirUri)
            Outcome.Success(Unit)
        } catch (e: IOException) {
            Outcome.Failure(
                error = FileOperationError.Unavailable(dirUri, e.message ?: "Unable to create directory: $dirUri"),
                cause = e,
            )
        }
    }
}

/**
 * Deletes the file at the given [uri].
 */
class DeleteCommand(
    private val uri: Uri,
) : FileCommand<Unit> {
    override suspend fun invoke(fs: FileSystemManager): Outcome<Unit, FileOperationError> {
        return try {
            fs.delete(uri)
            Outcome.Success(Unit)
        } catch (_: FileNotFoundException) {
            Outcome.Success(Unit)
        } catch (e: IOException) {
            Outcome.Failure(
                error = FileOperationError.Unavailable(uri, e.message ?: "Unable to delete file at: $uri"),
                cause = e,
            )
        }
    }
}

/**
 * A command that performs a file operation using the provided [FileSystemManager].
 *
 * @param T The type of the result produced by the command.
 */
internal fun interface FileCommand<T> {
    suspend operator fun invoke(fs: FileSystemManager): Outcome<T, FileOperationError>
}
