package app.smallthings.email.legacy.ui.settings.general

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException

/** Android's data bytes include its cache bytes. Query the current package and user on each distinct volume. */
internal data class PackageBytes(val code: Long, val data: Long, val cache: Long)

internal class PackageStorageUsage(private val context: Context) {
    fun readInstallVolume(): PackageBytes? = try {
        val manager = requireNotNull(context.getSystemService(StorageStatsManager::class.java))
        val volume = context.applicationInfo.storageUuid ?: StorageManager.UUID_DEFAULT
        val stats = manager.queryStatsForPackage(volume, context.packageName, Process.myUserHandle())
        require(stats.appBytes >= 0 && stats.dataBytes >= 0 && stats.cacheBytes in 0..stats.dataBytes)
        PackageBytes(stats.appBytes, stats.dataBytes, stats.cacheBytes)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    fun read(): PackageBytes? = try {
        val storage = requireNotNull(context.getSystemService(StorageManager::class.java))
        val statistics = requireNotNull(context.getSystemService(StorageStatsManager::class.java))
        val volumes = linkedSetOf<UUID>()
        val external = context.getExternalFilesDirs(null).toList() + context.externalCacheDirs.toList() + context.obbDirs.toList()
        require(external.none { it == null })
        for (path in listOf(context.dataDir, context.createDeviceProtectedStorageContext().dataDir) + installedApks()) {
            volumes += storage.getUuidForPath(path)
        }
        for (path in external.filterNotNull()) {
            // Emulated /storage paths are aliases for a private volume, not additional allocations.
            val volume = checkNotNull(storage.getStorageVolume(path))
            require(volume.state == Environment.MEDIA_MOUNTED || volume.state == Environment.MEDIA_MOUNTED_READ_ONLY)
            val uuid = when {
                Build.VERSION.SDK_INT >= 31 -> volume.storageUuid
                volume.uuid != null -> UUID.fromString(volume.uuid)
                volume.isPrimary && volume.isEmulated -> StorageManager.UUID_DEFAULT
                else -> null
            }
            volumes += checkNotNull(uuid ?: if (volume.isPrimary && volume.isEmulated) StorageManager.UUID_DEFAULT else null)
        }
        volumes += context.applicationInfo.storageUuid
        sumPackageVolumes(volumes) { volume ->
            val bytes = statistics.queryStatsForPackage(volume, context.packageName, Process.myUserHandle())
            PackageBytes(bytes.appBytes, bytes.dataBytes, bytes.cacheBytes)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    fun installedApks(): List<File> = context.applicationInfo.let { app ->
        (listOf(File(app.sourceDir)) + app.splitSourceDirs.orEmpty().map(::File)).distinct()
    }
}

internal fun sumPackageVolumes(volumes: Iterable<UUID>, query: (UUID) -> PackageBytes): PackageBytes {
    var code = 0L
    var data = 0L
    var cache = 0L
    for (volume in volumes.toSet()) {
        val bytes = query(volume)
        require(bytes.code >= 0 && bytes.data >= 0 && bytes.cache in 0..bytes.data)
        code = Math.addExact(code, bytes.code)
        data = Math.addExact(data, bytes.data)
        cache = Math.addExact(cache, bytes.cache)
    }
    Math.addExact(code, data)
    return PackageBytes(code, data, cache)
}

/** Local files and database payloads are logical lengths. Report only residuals consistent with both samples. */
internal fun reconcileStorage(
    platform: PackageBytes?, apkBytes: Long?, databases: Long?, attachments: Long?, bodies: Long?, images: Long?,
    eligible: Map<StorageCategory, Long?>, rendered: Long? = 0L,
): StorageOverview {
    val categories = mutableMapOf(
        StorageCategory.APP_CODE to (platform?.code ?: apkBytes), StorageCategory.MAIL_DATABASES to databases,
        StorageCategory.ATTACHMENTS to attachments, StorageCategory.OFFLINE_MESSAGES to bodies,
        StorageCategory.RENDERED_MESSAGES to rendered, StorageCategory.REMOTE_IMAGES to images, StorageCategory.OTHER_CACHE to null, StorageCategory.OTHER_DATA to null,
    )
    fun add(values: List<Long>): Long? = try { values.fold(0L, Math::addExact) } catch (_: ArithmeticException) { null }
    val measured = listOf(databases, attachments, bodies)
    val managedData = if (measured.all { it != null }) add(measured.filterNotNull()) else null
    val complete = platform != null && platform.cache <= platform.data && managedData != null && images != null &&
        rendered != null && rendered <= platform.cache && images <= platform.cache - rendered && managedData <= platform.data - platform.cache
    if (complete) {
        categories[StorageCategory.OTHER_CACHE] = platform!!.cache - images!! - rendered!!
        categories[StorageCategory.OTHER_DATA] = platform.data - platform.cache - managedData!!
    }
    val total = if (platform != null) add(listOf(platform.code, platform.data)) else
        categories.values.filterNotNull().takeIf { it.isNotEmpty() }?.let(::add)
    return StorageOverview(total, platform == null, categories, platform?.cache, eligible,
        platform?.code, platform?.data, complete)
}
