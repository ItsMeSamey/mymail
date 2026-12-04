package app.smallthings.email.legacy.ui.settings.general

import app.smallthings.email.android.R
import app.smallthings.email.legacy.provider.AttachmentTempFileProvider
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.text.DateFormat
import java.util.Date
import java.util.TreeMap
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

/** One-level detail for files with an established Mail owner. Input cursors are compared, never resolved as paths. */
internal class ProtectedStorageFiles(
    private val cache: File,
    private val data: File,
    private val resolveString: (Int) -> String,
) {
    private data class Source(val key: String, val directory: File, val labelRes: (String) -> Int?)

    suspend fun page(category: StorageCategory, group: String, after: String?): StoragePage {
        require(after == null || after.length <= 240)
        val sources = when {
            category == StorageCategory.OTHER_CACHE && group == CACHE -> listOf(
                Source("cache", cache) { name ->
                    when {
                        EXPORTED.matches(name) -> R.string.storage_files_attachment_preview
                        TEMP_ATTACHMENT.matches(name) -> R.string.storage_files_attachment_in_progress
                        TEMP_BODY.matches(name) -> R.string.storage_files_temporary_body
                        else -> null
                    }
                },
                Source("preview", AttachmentTempFileProvider.existingCacheDirectory(cache)) { name ->
                    if (PREVIEW.matches(name)) R.string.storage_files_viewer_copy else null
                },
                Source("camera", File(cache, "captureImage")) { name -> if (CAMERA.matches(name)) R.string.storage_files_camera_image else null },
            )
            category == StorageCategory.OTHER_DATA && group == DATA -> listOf(
                Source("data", data) { name -> if (name == "email-sync-debug.txt") R.string.storage_files_sync_debug else null },
                Source("avatar", File(data, "account_avatars")) { name -> if (AVATAR.matches(name)) R.string.storage_files_account_image else null },
            )
            else -> throw IllegalArgumentException("Unknown storage group")
        }
        if (Files.isSymbolicLink(cache.toPath()) || Files.isSymbolicLink(data.toPath())) throw IOException("Storage unavailable")
        val next = TreeMap<String, StorageItem>()
        for (source in sources) {
            val root = source.directory.toPath()
            if (Files.notExists(root, NOFOLLOW_LINKS)) continue
            if (!Files.isDirectory(root, NOFOLLOW_LINKS)) throw IOException("Storage group unavailable")
            Files.newDirectoryStream(root).use { entries ->
                for (path in entries) {
                    coroutineContext.ensureActive()
                    val name = path.fileName.toString()
                    val label = source.labelRes(name) ?: continue
                    val key = "${source.key}/$name"
                    if ((after != null && key <= after) || (next.size == 41 && key >= next.lastKey())) continue
                    val stat = try { Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS) }
                        catch (_: NoSuchFileException) { continue }
                    if (!stat.isRegularFile) continue
                    val date = DateFormat.getDateTimeInstance().format(Date(stat.lastModifiedTime().toMillis()))
                    val expiredId = if (source.key == "preview" && name.endsWith(".pending")) {
                        AttachmentTempFileProvider.expiredCopyId(cache, name, stat)
                    } else null
                    val title = if (expiredId != null) R.string.storage_files_expired_copy else label
                    next[key] = StorageItem(expiredId ?: key, resolveString(title), "$name · $date", stat.size(), expiredId != null)
                    if (next.size > 41) next.pollLastEntry()
                }
            }
        }
        val rows = next.values.take(40)
        return StoragePage(rows, if (next.size > 40) next.keys.elementAt(39) else null)
    }

    companion object {
        const val CACHE = "owned-cache-files"
        const val DATA = "owned-data-files"
        private val EXPORTED = Regex("attachment_[0-9a-f]{64}_[0-9a-f]{64}")
        private val TEMP_ATTACHMENT = Regex("attachment-?[0-9]+[.](?:partial|tmp)")
        private val PREVIEW = Regex("(?:attachment--?[0-9]+[.]pending|complete-attachment--?[0-9]+)")
        private val TEMP_BODY = Regex("body-?[0-9]+[.]tmp")
        private val CAMERA = Regex("IMG_[0-9]+[.]jpg")
        private val AVATAR = Regex("[0-9A-Fa-f-]{36}(?:-[0-9A-Fa-f-]{36})?[.](?:jpg|png)")
    }
}
