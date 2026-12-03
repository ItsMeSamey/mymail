package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import app.smallthings.email.compat.html.cleaner.RenderedMessageCache
import app.smallthings.email.legacy.view.ReaderImageStore
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

/** Dashboard figures are allocations. The cache owners separately report logical item and quota sizes. */
internal class SettingsStorageScan(private val context: Context) {
    private val installVolume = context.applicationInfo.storageUuid ?: StorageManager.UUID_DEFAULT
    private val ce = context.dataDir
    private val de = context.createDeviceProtectedStorageContext().dataDir

    private data class External(val path: File, val volume: UUID?)
    private val volumes = context.getSystemService(StorageManager::class.java)?.storageVolumes
    private val external = volumes.orEmpty().filter {
        it.state == Environment.MEDIA_MOUNTED || it.state == Environment.MEDIA_MOUNTED_READ_ONLY
    }.flatMap { volume ->
        val path = if (Build.VERSION.SDK_INT >= 30) volume.directory else {
            if (volume.isPrimary) {
                @Suppress("DEPRECATION")
                Environment.getExternalStorageDirectory()
            } else null
        } ?: return@flatMap emptyList()
        val uuid = (if (Build.VERSION.SDK_INT >= 31) volume.storageUuid else null)
            ?: volume.uuid?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        val id = uuid ?: StorageManager.UUID_DEFAULT.takeIf { volume.isPrimary && volume.isEmulated }
        listOf(
            External(File(path, "Android/data/${context.packageName}"), id),
            External(File(path, "Android/media/${context.packageName}"), id),
        )
    }
    private val matchingExternal = external.filter { it.volume == installVolume }.map(External::path)
    private val knownRoots = listOf(ce, de) + matchingExternal
    private val ceCache = File(ce, "cache")
    private val caches = setOf(ceCache, File(ce, "code_cache"), File(de, "cache"), File(de, "code_cache")) +
        matchingExternal.filter { it.parentFile?.name == "data" }.map { File(it, "cache") }
    private val images = ReaderImageStore.cacheDirectory(ceCache).toPath()
    private val rendered = RenderedMessageCache.cacheDirectory(ceCache).toPath()
    private val cacheCategories = setOf(StorageCategory.REMOTE_IMAGES, StorageCategory.RENDERED_MESSAGES, StorageCategory.OTHER_CACHE)
    private val dataCategories = visibleStorageCategories.filterNot { it in cacheCategories }
    private val meter = AllocatedFiles()

    suspend fun readCache(): Map<StorageCategory, Long?> = scan(caches, cacheCategories) { path ->
        when {
            path.startsWith(images) -> StorageCategory.REMOTE_IMAGES
            path.startsWith(rendered) -> StorageCategory.RENDERED_MESSAGES
            else -> StorageCategory.OTHER_CACHE
        }
    }

    suspend fun readData(
        mailDatabases: Set<File>?,
        parts: Map<File, StorageCategory>?,
    ): Map<StorageCategory, Long?> {
        val result = scan(knownRoots, dataCategories, caches) { path ->
            val file = path.toFile()
            when {
                mailDatabases != null && file in mailDatabases -> StorageCategory.MAIL_DATABASES
                else -> parts?.get(file) ?: StorageCategory.OTHER_DATA
            }
        }
        // Any unclassified allocations are included in other data. Leave the affected labels unavailable.
        return result.filterKeys {
            when (it) {
                StorageCategory.MAIL_DATABASES -> mailDatabases != null
                StorageCategory.ATTACHMENTS, StorageCategory.OFFLINE_MESSAGES -> parts != null
                else -> true
            }
        }
    }

    suspend fun otherVolumes(): Long? {
        val roots = external.filter { it.volume != installVolume }.map(External::path)
        if (roots.isEmpty()) return null
        return try {
            AllocatedFiles().sum(roots) { StorageCategory.OTHER_DATA }.getOrDefault(StorageCategory.OTHER_DATA, 0L)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun scan(
        roots: Iterable<File>,
        categories: Iterable<StorageCategory>,
        excluded: Set<File> = emptySet(),
        categoryAt: (Path) -> StorageCategory,
    ): Map<StorageCategory, Long?> = try {
        val totals = meter.sum(roots, excluded, categoryAt)
        categories.associateWith { totals.getOrDefault(it, 0L) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        categories.associateWith { null }
    }
}

/** One allocation per inode, even if the path is reported under multiple package roots. */
private class AllocatedFiles {
    private data class Inode(val device: Long, val number: Long)
    private val directories = mutableSetOf<Inode>()
    private val links = mutableMapOf<Inode, StorageCategory>()

    suspend fun sum(
        roots: Iterable<File>,
        excluded: Set<File> = emptySet(),
        categoryAt: (Path) -> StorageCategory,
    ): Map<StorageCategory, Long> {
        val active = coroutineContext
        val skip = excluded.map { it.toPath() }.toSet()
        val totals = mutableMapOf<StorageCategory, Long>()
        val pending = ArrayDeque<Path>()
        roots.forEach { pending.add(it.toPath()) }
        while (pending.isNotEmpty()) {
            active.ensureActive()
            val path = pending.removeLast()
            if (path in skip) continue
            val stat = try {
                Os.lstat(path.toString())
            } catch (failure: ErrnoException) {
                if (failure.errno == OsConstants.ENOENT) continue
                throw failure
            }
            val inode = Inode(stat.st_dev, stat.st_ino)
            val category = categoryAt(path)
            if (OsConstants.S_ISDIR(stat.st_mode)) {
                if (!directories.add(inode)) continue
                Files.newDirectoryStream(path).use { children ->
                    for (child in children) {
                        active.ensureActive()
                        pending.add(child)
                    }
                }
            } else if (stat.st_nlink > 1) {
                val earlier = links.putIfAbsent(inode, category)
                if (earlier != null) {
                    if (earlier != category) throw IOException("Storage allocation has multiple owners")
                    continue
                }
            }
            totals[category] = Math.addExact(totals.getOrDefault(category, 0L), Math.multiplyExact(stat.st_blocks, 512L))
        }
        return totals
    }
}

internal fun settingsStorageOverview(
    stats: PackageBytes?,
    categories: Map<StorageCategory, Long?> = emptyMap(),
    otherVolumes: Long? = null,
): StorageOverview {
    val complete = visibleStorageCategories.all { categories[it] != null }
    val cacheCategories = listOf(StorageCategory.REMOTE_IMAGES, StorageCategory.RENDERED_MESSAGES, StorageCategory.OTHER_CACHE)
    fun sum(values: List<Long>): Long? =
        try { values.fold(0L, Math::addExact) } catch (_: ArithmeticException) { null }
    val measured = sum(visibleStorageCategories.mapNotNull(categories::get)).takeIf {
        visibleStorageCategories.any { category -> categories[category] != null }
    }
    val cache = if (cacheCategories.all { categories[it] != null }) sum(cacheCategories.mapNotNull(categories::get)) else null
    val remainder = if (complete && stats != null && measured != null && cache != null &&
        cache <= stats.cache && measured - cache <= stats.data - stats.cache
    ) stats.data - measured else null
    return StorageOverview(
        totalBytes = stats?.data ?: measured,
        estimated = stats == null,
        categories = categories,
        cacheBytes = stats?.cache ?: cache,
        dataBytes = stats?.data,
        breakdownMatchesTotal = if (stats == null) complete && measured != null else remainder != null,
        unattributedBytes = remainder,
        otherVolumesBytes = otherVolumes,
    )
}
