package app.smallthings.email.legacy.ui.settings.general

import android.content.Context
import android.os.SystemClock
import app.smallthings.email.android.R
import app.smallthings.email.compat.html.cleaner.RenderedMessageCache
import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.mailstore.StorageFilesProviderFactory
import app.smallthings.email.legacy.provider.AttachmentTempFileProvider
import app.smallthings.email.legacy.view.ReaderImageStore
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class DefaultLocalStorageManager(
    private val context: Context,
    private val accounts: LegacyAccountManager,
    private val files: StorageFilesProviderFactory,
    private val parts: MailPartStorage,
    private val images: () -> ReaderImageStore,
) : LocalStorageManager {
    private val platform = PackageStorageUsage(context)
    private val mailCategories = setOf(StorageCategory.ATTACHMENTS, StorageCategory.OFFLINE_MESSAGES)
    private val overviewLock = Mutex()
    private data class StorageRevision(val mail: Long, val images: Long, val rendered: Long)
    private data class CachedOverview(val report: StorageUsageReport, val time: Long, val revision: StorageRevision)
    @Volatile private var overviewCache: CachedOverview? = null
    private data class Group(val path: File, val label: String, val detail: String? = null, val childId: String? = null)

    private fun databases(allowed: Set<String>? = null) = accounts.findAll().filter { allowed == null || it.id.toString() in allowed }.flatMap { account ->
        val db = files.createStorageFilesProvider(account.id).getDatabaseFileForReading()
        listOf("", "-wal", "-shm", "-journal").map { suffix ->
            Group(File(db.path + suffix), db.name + suffix, account.name)
        }
    }

    override suspend fun overview(): StorageOverview = overviewUpdates().last()

    override fun cachedOverview(): StorageUsageReport? = overviewCache?.takeIf {
        SystemClock.elapsedRealtime() - it.time < OVERVIEW_CACHE_MILLIS && it.revision == storageRevision()
    }?.report

    private fun storageRevision() = StorageRevision(
        StorageQuotaMaintenance.revisions.value, images().cacheRevisions.value, RenderedMessageCache.revisions.value,
    )

    override fun overviewUpdates(): Flow<StorageOverview> = flow {
        val start = storageRevision()
        val stats = platform.readInstallVolume()
        val platformOverview = settingsStorageOverview(stats)
        if (stats != null) emit(platformOverview)
        overviewLock.withLock {
            fun unchanged() = storageRevision() == start
            if (!unchanged()) return@withLock emit(platformOverview)
            val scanner = SettingsStorageScan(context)
            val cache = scanner.readCache()
            if (!unchanged()) return@withLock emit(platformOverview)
            emit(settingsStorageOverview(stats, cache))
            val fileCategories = available { parts.diskCategories() }
            val databasePaths = available { databases().map { it.path }.toSet() }
            val categories = cache + scanner.readData(databasePaths, fileCategories)
            val classified = settingsStorageOverview(stats, categories)
            if (!unchanged()) return@withLock emit(platformOverview)
            emit(classified)
            val otherVolumes = scanner.otherVolumes()
            if (!unchanged()) return@withLock emit(platformOverview)
            val measured = classified.copy(otherVolumesBytes = otherVolumes)
            if (measured.breakdownMatchesTotal && stats != null) {
                overviewCache = CachedOverview(StorageUsageReport(measured, System.currentTimeMillis()),
                    SystemClock.elapsedRealtime(), start)
            }
            emit(measured)
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun readApprovedOverview(accounts: Set<String>): StorageOverview = measure(accounts)

    private suspend fun measure(readOnlyAccounts: Set<String>?): StorageOverview = withContext(Dispatchers.IO) {
        val usage = available { parts.usage(readOnlyAccounts) }
        val raw = available { measureLocalFiles(databases(readOnlyAccounts).map { it.path }) }
        val (allVolumes, install) = platform.read()
        val apkBytes = if (allVolumes == null) available { measureLocalFiles(platform.installedApks()) } else null
        reconcileStorage(allVolumes, apkBytes,
            raw, usage?.attachments, usage?.bodies, available { measureLocalFiles(listOf(ReaderImageStore.cacheDirectory(context))) },
            usage?.eligible.orEmpty(), available { RenderedMessageCache.snapshotBytes() }, installVolume = install, inline = usage?.inline)
    }

    override suspend fun list(category: StorageCategory, after: String?): StoragePage = withContext(Dispatchers.IO) {
        if (category == StorageCategory.RENDERED_MESSAGES) {
            val bytes = measureLocalFiles(listOf(RenderedMessageCache.cacheDirectory(context)))
            val items = if (bytes == 0L || after != null) emptyList() else listOf(
                StorageItem("rendered-layouts", context.getString(R.string.storage_rendered_files), null, bytes, true, browsable = true),
            )
            return@withContext StoragePage(items, null)
        }
        if (category in mailCategories) return@withContext parts.page(category, after)
        if (category == StorageCategory.REMOTE_IMAGES) {
            val entries = images().pageEntries(after, 41)
            val items = entries.take(40).map { StorageItem(it.id, "${it.mimeType} · ${it.key.take(12)}",
                java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it.modifiedAtMillis)), it.bytes, true) }
            return@withContext StoragePage(items, if (entries.size > 40) entries[39].key else null)
        }
        val roots = when (category) {
            StorageCategory.APP_CODE -> platform.installedApks().map { Group(it, it.name) }
            StorageCategory.MAIL_DATABASES -> databases()
            StorageCategory.OTHER_CACHE -> listOf(Group(context.cacheDir, context.getString(R.string.storage_files_app_cache), childId = ProtectedStorageFiles.CACHE),
                Group(context.codeCacheDir, context.getString(R.string.storage_files_code_cache))) +
                context.externalCacheDirs.filterNotNull().map { Group(it, context.getString(R.string.storage_files_external_cache)) }
            StorageCategory.OTHER_DATA -> listOf(Group(context.filesDir, context.getString(R.string.storage_files_app_files), childId = ProtectedStorageFiles.DATA),
                Group(File(context.applicationInfo.dataDir, "shared_prefs"), context.getString(R.string.storage_files_preferences)),
                Group(context.noBackupFilesDir, context.getString(R.string.storage_files_private_data))) +
                context.getExternalFilesDirs(null).filterNotNull().map { Group(it, context.getString(R.string.storage_files_external_files)) }
            else -> error("Unknown storage category")
        }.distinctBy { it.path.absolutePath }
        val skip = after?.toInt()?.also { require(it >= 0) } ?: 0
        val groups = roots.filter { !java.nio.file.Files.notExists(it.path.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) }
            .drop(skip).take(41)
        val rows = groups.take(40).mapIndexed { index, group ->
            val excluded = if (category == StorageCategory.OTHER_CACHE) {
                arrayOf(ReaderImageStore.cacheDirectory(context), RenderedMessageCache.cacheDirectory(context))
            } else emptyArray()
            StorageItem(group.childId ?: "${category.name}:${skip + index}", group.label, group.detail,
                available { measureLocalFiles(listOf(group.path), *excluded) }, false, group.childId != null)
        }
        StoragePage(rows, if (groups.size > 40) (skip + rows.size).toString() else null)
    }

    override suspend fun listGroup(category: StorageCategory, id: String, after: String?): StoragePage =
        withContext(Dispatchers.IO) {
            if (category == StorageCategory.RENDERED_MESSAGES) {
                require(id == "rendered-layouts")
                val files = RenderedMessageCache.page(after, 41)
                val rows = files.take(40).map { file ->
                    StorageItem(file.removalHandle ?: file.id, context.getString(R.string.storage_rendered_file, file.id.takeLast(12)),
                        null, file.bytes, file.removalHandle != null)
                }
                StoragePage(rows, if (files.size > 40) files[39].id else null)
            } else {
                ProtectedStorageFiles(context.cacheDir, context.filesDir, context::getString).page(category, id, after)
            }
        }

    override suspend fun remove(category: StorageCategory, id: String): Boolean = when (category) {
        in mailCategories -> StorageQuotaMaintenance.removeWhileIdle { parts.remove(category, id) }
        StorageCategory.RENDERED_MESSAGES -> withContext(Dispatchers.IO) {
            if (id != "rendered-layouts") RenderedMessageCache.removeEntry(id) else {
                RenderedMessageCache.clear()
                true
            }
        }
        StorageCategory.REMOTE_IMAGES -> images().removeEntry(id)
        StorageCategory.OTHER_CACHE -> withContext(Dispatchers.IO) {
            AttachmentTempFileProvider.removeExpiredCopy(context.cacheDir, id).also { removed ->
                if (removed) StorageQuotaMaintenance.contentChanged()
            }
        }
        else -> false
    }

    private inline fun <T> available(read: () -> T): T? = try { read() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }

    private companion object {
        const val OVERVIEW_CACHE_MILLIS = 5 * 60 * 1000L
    }
}
