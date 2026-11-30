package app.smallthings.email.legacy.ui.settings.general

import app.smallthings.email.legacy.mailstore.StorageFilesProvider
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

internal data class StorageUsage(
    val mailDatabases: Long?,
    val attachments: Long?,
    val remoteImages: Long?,
) {
    val categoryBytes: List<Long?> get() = listOf(mailDatabases, attachments, remoteImages)
}

internal suspend fun readStorageUsage(stores: List<StorageFilesProvider>?, remoteImages: File): StorageUsage {
    val seenFiles = mutableSetOf<Any>()
    return StorageUsage(
        mailDatabases = stores?.let { accounts ->
            measureFiles(seenFiles) {
                accounts.flatMap { store ->
                    val database = store.getDatabaseFile()
                    listOf(database, File("${database.path}-wal"), File("${database.path}-shm"),
                        File("${database.path}-journal"))
                }
            }
        },
        attachments = stores?.let { accounts ->
            measureFiles(seenFiles) { accounts.map { it.getAttachmentDirectory() } }
        },
        remoteImages = measureFiles(seenFiles) { listOf(remoteImages) },
    )
}

private suspend fun measureFiles(seenFiles: MutableSet<Any>, getRoots: () -> List<File>): Long? {
    val context = coroutineContext
    val categoryFiles = mutableSetOf<Any>()
    var bytes = 0L
    val visitor = object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            context.ensureActive()
            return FileVisitResult.CONTINUE
        }

        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            context.ensureActive()
            if (attrs.isRegularFile) {
                val identity = attrs.fileKey() ?: file.toAbsolutePath().normalize()
                if (identity !in seenFiles && categoryFiles.add(identity)) bytes += attrs.size()
            }
            return FileVisitResult.CONTINUE
        }

        override fun visitFileFailed(file: Path, error: IOException): FileVisitResult {
            context.ensureActive()
            // Cache eviction and database checkpoints can remove files during a measurement.
            if (error is NoSuchFileException) return FileVisitResult.CONTINUE
            throw error
        }
    }
    return try {
        for (root in getRoots()) {
            context.ensureActive()
            Files.walkFileTree(root.toPath(), visitor)
        }
        seenFiles.addAll(categoryFiles)
        bytes
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
