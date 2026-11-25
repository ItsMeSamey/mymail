package app.smallthings.email.core.file

import android.content.ContentResolver
import com.eygraber.uri.Uri
import com.eygraber.uri.toAndroidUri
import java.io.File
import kotlinx.io.IOException
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import kotlinx.io.asSink
import kotlinx.io.asSource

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
