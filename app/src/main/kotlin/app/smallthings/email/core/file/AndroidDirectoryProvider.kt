package app.smallthings.email.core.file

import android.content.ContentResolver
import android.content.Context
import androidx.core.net.toUri
import app.smallthings.email.core.file.command.CopyCommand
import app.smallthings.email.core.file.command.CreateDirectoriesCommand
import app.smallthings.email.core.file.command.DeleteCommand
import com.eygraber.uri.Uri
import com.eygraber.uri.toAndroidUri
import com.eygraber.uri.toKmpUri
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import kotlinx.io.asSink
import kotlinx.io.asSource
import net.thunderbird.components.core.outcome.Outcome

/**
 * Android implementation of [DirectoryProvider].
 *
 * @param context The Android context.
 */
class AndroidDirectoryProvider(
    private val context: Context,
) : DirectoryProvider {
    override fun getCacheDir(): Uri {
        return context.cacheDir.toUri().toKmpUri()
    }

    override fun getFilesDir(): Uri {
        return context.filesDir.toUri().toKmpUri()
    }
}

/**
 * Android file operations use [ContentResolver], with local file deletion handled by [File].
 */
class AndroidFileSystemManager(
    private val contentResolver: ContentResolver,
) : FileSystemManager {
    override fun openSink(uri: Uri, mode: WriteMode): RawSink? {
        // Map WriteMode to ContentResolver open modes: "wt" (truncate) or "wa" (append)
        val androidMode = when (mode) {
            WriteMode.Truncate -> "wt"
            WriteMode.Append -> "wa"
        }
        return try {
            contentResolver.openOutputStream(uri.toAndroidUri(), androidMode)?.asSink()
        } catch (error: SecurityException) {
            throw IOException("Permission denied to open destination", error)
        }
    }

    override fun openSource(uri: Uri): RawSource? {
        return try {
            contentResolver.openInputStream(uri.toAndroidUri())?.asSource()
        } catch (error: SecurityException) {
            throw IOException("Permission denied to open source", error)
        }
    }

    @Suppress("ThrowsCount")
    override fun delete(uri: Uri) {
        try {
            val androidUri = uri.toAndroidUri()
            if (androidUri.scheme == "file") {
                // URI.path decodes escaped names and excludes the cache-version query.
                val path = androidUri.path
                if (path.isNullOrEmpty()) throw IOException("Missing path for deletion: $uri")
                val file = File(path)
                if (!file.delete() && file.exists()) throw IOException("Failed to delete file at: $uri")
                return
            }

            val rowsDeleted = contentResolver.delete(androidUri, null, null)
            if (rowsDeleted == -1) {
                // If rowsDeleted is -1, this indicates a more general failure
                throw IOException("Failed to delete file at: $uri")
            }
        } catch (error: SecurityException) {
            throw IOException("Permission denied to delete file at: $uri", error)
        } catch (error: IllegalArgumentException) {
            throw IOException("Invalid URI for deletion: $uri", error)
        }
    }

    override fun createDirectories(uri: Uri) {
        // On Android, directory creation is only supported for file:// URIs via java.io.File
        val androidUri = uri.toAndroidUri()
        val scheme = androidUri.scheme
        if (scheme != null && scheme != "file") {
            throw IOException("Unsupported URI scheme for creating directories: $scheme")
        }
        val path = androidUri.path ?: throw IOException("Missing path for URI: $uri")
        val file = File(path)
        try {
            if (file.isDirectory || file.mkdirs() || file.isDirectory) return
        } catch (error: SecurityException) {
            throw IOException("Permission denied to create directories", error)
        }
        throw IOException("Failed to create directories for: $uri")
    }
}

class AndroidMimeTypeResolver(
    private val getType: (Uri) -> String?,
) : MimeTypeResolver {

    override fun getMimeType(uri: Uri): MimeType? {
        return when (getType(uri)) {
            "image/jpeg" -> MimeType.JPEG
            "image/png" -> MimeType.PNG
            "application/pdf" -> MimeType.PDF
            else -> null
        }
    }
}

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

/**
 * An interface to provide platform-specific directories.
 */
interface DirectoryProvider {

    /**
     * Get the cache directory URI.
     *
     * @return The [Uri] of the cache directory.
     */
    fun getCacheDir(): Uri

    /**
     * Get the files directory URI.
     *
     * @return The [Uri] of the files directory.
     */
    fun getFilesDir(): Uri
}

/**
 * Common file operation errors.
 */
sealed interface FileOperationError {
    /** Endpoint couldn't be opened or accessed. */
    data class Unavailable(val uri: Uri, val message: String? = null) : FileOperationError

    /** Failed while reading from the source. */
    data class ReadFailed(val uri: Uri, val message: String? = null) : FileOperationError

    /** Failed while writing to the destination. */
    data class WriteFailed(val uri: Uri, val message: String? = null) : FileOperationError

    /** Fallback when the error type can't be determined. */
    data class Unknown(val message: String? = null) : FileOperationError
}

/**
 * MIME type representation.
 */
enum class MimeType {
    JPEG,
    PNG,
    PDF,
}

/**
 * Resolver for MIME types.
 */
interface MimeTypeResolver {
    fun getMimeType(uri: Uri): MimeType?
}

/**
 * Indicates how a sink should be opened for writing.
 *
 * - [Truncate]: Overwrite existing content or create if missing
 * - [Append]: Append to existing content or create if missing
 */
enum class WriteMode {
    Truncate,
    Append,
}
