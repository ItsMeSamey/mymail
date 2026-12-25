package app.smallthings.email.core.file

import com.eygraber.uri.Uri
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import net.thunderbird.components.core.outcome.Outcome

/**
 * File manager for common file operations.
 */
interface FileManager {
    /**
     * Copy data from [sourceUri] to [destinationUri].
     *
     * @param sourceUri The [Uri] of the source file.
     * @param destinationUri The [Uri] of the destination file.
     * @return [Outcome] with [Unit] on success or [FileOperationError] on failure.
     */
    suspend fun copy(sourceUri: Uri, destinationUri: Uri): Outcome<Unit, FileOperationError>

    /**
     * Delete the file at the given [uri].
     *
     * @param uri The [Uri] of the file to delete.
     * @return [Outcome] with [Unit] on success or [FileOperationError] on failure.
     */
    suspend fun delete(uri: Uri): Outcome<Unit, FileOperationError>

    /**
     * Create the directory at [uri], including any missing parent directories.
     *
     * @param uri The [Uri] of the directory to create.
     * @return [Outcome] with [Unit] on success or [FileOperationError] on failure.
     */
    suspend fun createDirectories(uri: Uri): Outcome<Unit, FileOperationError>
}

/**
 * An interface for file system operations that are platform-specific.
 */
interface FileSystemManager {
    /**
     * Opens a sink for writing to a URI.
     *
     * Implementations must honor the requested [mode]:
     * - [WriteMode.Truncate]: overwrite existing content (truncate) or create if missing
     * - [WriteMode.Append]: append to existing content or create if missing
     *
     * @param uri The URI to open a sink for
     * @param mode The write mode (truncate/append), defaults to [WriteMode.Truncate]
     * @return A sink for writing to the URI, or null if the URI couldn't be opened
     */
    fun openSink(uri: Uri, mode: WriteMode = WriteMode.Truncate): RawSink?

    /**
     * Opens a source for reading from a URI.
     *
     * @param uri The URI to open a source for
     * @return A source for reading from the URI, or null if the URI couldn't be opened
     */
    fun openSource(uri: Uri): RawSource?

    /**
     * Deletes the file at the given [uri].
     *
     * @param uri The [Uri] of the file to delete.
     * @throws kotlinx.io.IOException if the deletion fails.
     */
    fun delete(uri: Uri)

    /**
     * Create the directory at [uri], including any missing parent directories.
     * If the directory already exists, this should succeed.
     *
     * @throws kotlinx.io.IOException if the creation fails or the scheme is unsupported.
     */
    fun createDirectories(uri: Uri)
}
