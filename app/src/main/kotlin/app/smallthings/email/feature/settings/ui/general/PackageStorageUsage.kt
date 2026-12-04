package app.smallthings.email.legacy.ui.settings.general

import app.smallthings.email.backend.StorageBackend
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

internal data class PackageMeasurements(val allVolumes: PackageBytes?, val installVolume: PackageBytes?)

internal class PackageStorageUsage(private val context: Context) {
    private fun StorageStatsManager.readVolume(volume: UUID): PackageBytes {
        val stats = queryStatsForPackage(volume, context.packageName, Process.myUserHandle())
        require(stats.appBytes >= 0 && stats.dataBytes >= 0 && stats.cacheBytes in 0..stats.dataBytes)
        return PackageBytes(stats.appBytes, stats.dataBytes, stats.cacheBytes)
    }

    fun readInstallVolume(): PackageBytes? = try {
        val manager = requireNotNull(context.getSystemService(StorageStatsManager::class.java))
        manager.readVolume(context.applicationInfo.storageUuid ?: StorageManager.UUID_DEFAULT)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    fun read(): PackageMeasurements {
        var install: PackageBytes? = null
        val aggregate = try {
            val storage = requireNotNull(context.getSystemService(StorageManager::class.java))
            val statistics = requireNotNull(context.getSystemService(StorageStatsManager::class.java))
            val installVolume = context.applicationInfo.storageUuid ?: StorageManager.UUID_DEFAULT
            val volumes = linkedSetOf(installVolume)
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
            sumPackageVolumes(volumes) { volume ->
                statistics.readVolume(volume).also { if (volume == installVolume) install = it }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        return PackageMeasurements(aggregate, install ?: readInstallVolume())
    }

    fun installedApks(): List<File> = context.applicationInfo.let { app ->
        (listOf(File(app.sourceDir)) + app.splitSourceDirs.orEmpty().map(::File)).distinct()
    }
}

internal fun sumPackageVolumes(volumes: Iterable<UUID>, query: (UUID) -> PackageBytes): PackageBytes =
    StorageBackend.sum(volumes.toSet().map(query))

/** Logical SQLite and file lengths belong to the historical whole-app protocol response. */
internal fun reconcileStorage(
    platform: PackageBytes?, apkBytes: Long?, databases: Long?, attachments: Long?, bodies: Long?, images: Long?,
    eligible: Map<StorageCategory, Long?>, rendered: Long? = 0L, installVolume: PackageBytes? = null, inline: Long? = 0L,
): StorageOverview = StorageBackend.logical(platform, installVolume, mapOf(
    StorageCategory.APP_CODE to apkBytes, StorageCategory.MAIL_DATABASES to databases,
    StorageCategory.ATTACHMENTS to attachments, StorageCategory.OFFLINE_MESSAGES to bodies,
    StorageCategory.REMOTE_IMAGES to images, StorageCategory.RENDERED_MESSAGES to rendered,
), eligible, inline)
