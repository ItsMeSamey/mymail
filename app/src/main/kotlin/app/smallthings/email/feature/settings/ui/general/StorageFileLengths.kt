package app.smallthings.email.legacy.ui.settings.general

import app.smallthings.email.backend.StorageBackend
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

/** Never follow links. Only multiply linked files need identities retained during this scan. */
internal suspend fun measureLocalFiles(roots: List<File>, vararg excluded: File): Long {
    val excludedPaths = excluded.map { it.toPath() }.toSet()
    val active = coroutineContext
    val links = mutableSetOf<Any>()
    val total = StorageBackend.ByteCounter()
    val visitor = object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            active.ensureActive()
            return if (dir in excludedPaths) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
        }
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            active.ensureActive()
            if (attrs.isRegularFile && file !in excludedPaths) {
                if (storageLinkCount(file) == 1L || links.add(attrs.fileKey() ?: throw IOException("File identity unavailable"))) {
                    total.add(attrs.size())
                }
            }
            return FileVisitResult.CONTINUE
        }
    }
    for (root in roots.distinct()) {
        active.ensureActive()
        try {
            if (Files.isSymbolicLink(root.toPath())) throw IOException("Storage root unavailable")
            Files.walkFileTree(root.toPath(), visitor)
        } catch (_: NoSuchFileException) {
            if (!Files.notExists(root.toPath(), NOFOLLOW_LINKS)) throw IOException("Storage changed during measurement")
        }
    }
    return total.finish()
}

internal fun storageLinkCount(path: Path): Long = try {
    (Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS) as Number).toLong()
} catch (_: UnsupportedOperationException) {
    android.system.Os.lstat(path.toString()).st_nlink.toLong()
} catch (_: IllegalArgumentException) {
    android.system.Os.lstat(path.toString()).st_nlink.toLong()
}
