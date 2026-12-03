package app.smallthings.email.legacy.ui.settings.general

import app.smallthings.email.legacy.provider.AttachmentTempFileProvider
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.util.PriorityQueue
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Only the attachment owner can establish that a preview is unpublished, inactive and expired. */
internal class TemporaryPreviewQuota(private val cache: File) : MailPartQuotaStore {
    private data class Preview(val token: String, val name: String, val bytes: Long, val modified: FileTime)

    override suspend fun plan(category: StorageCategory, limit: Int, targetBytes: Long): MailQuotaPlan =
        withContext(Dispatchers.IO) {
            require(category == StorageCategory.OTHER_CACHE && limit in 1..100 && targetBytes >= 0)
            val root = AttachmentTempFileProvider.existingCacheDirectory(cache).toPath()
            if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return@withContext MailQuotaPlan(0, emptyList())
            val order = compareBy<Preview> { it.modified }.thenBy { it.name }
            val oldest = PriorityQueue(order.reversed())
            var bytes = 0L
            Files.newDirectoryStream(root, "*.pending").use { entries ->
                for (path in entries) {
                    coroutineContext.ensureActive()
                    val stat = try {
                        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                    } catch (_: NoSuchFileException) {
                        continue
                    }
                    val name = path.fileName.toString()
                    val token = AttachmentTempFileProvider.expiredCopyId(cache, name, stat) ?: continue
                    val size = stat.size()
                    if (size <= 0) continue
                    bytes = Math.addExact(bytes, size)
                    oldest.add(Preview(token, name, size, stat.lastModifiedTime()))
                    if (oldest.size > limit) oldest.remove()
                }
            }
            val candidates = if (bytes <= targetBytes) emptyList() else oldest.sortedWith(order)
                .map { StorageItem(it.token, it.name, null, it.bytes, true) }
            MailQuotaPlan(bytes, candidates)
        }

    override suspend fun remove(category: StorageCategory, id: String, stillAllowed: () -> Boolean): Boolean =
        withContext(Dispatchers.IO) {
            category == StorageCategory.OTHER_CACHE &&
                AttachmentTempFileProvider.removeExpiredCopy(cache, id) { stillAllowed() }
        }
}
