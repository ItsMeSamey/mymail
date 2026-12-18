package app.smallthings.email.legacy.ui.settings.general

import app.smallthings.email.core.android.account.LegacyAccountManager
import app.smallthings.email.legacy.mailstore.StorageFilesProvider
import app.smallthings.email.legacy.mailstore.StorageFilesProviderFactory
import app.smallthings.email.legacy.mailstore.attachmentsForInspection
import app.smallthings.email.legacy.mailstore.databaseForInspection
import app.smallthings.email.backend.StorageBackend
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private fun StorageOverview.hasNewAndroidTotals(previous: StorageOverview?): Boolean =
    !estimated && dataBytes != null && (dataBytes != previous?.dataBytes || cacheBytes != previous?.cacheBytes ||
            installVolume?.code != previous?.installVolume?.code)

internal data class StorageUsage(
    val mailDatabases: Long?,
    val attachments: Long?,
    val remoteImages: Long?,
) {
    val categoryBytes: List<Long?> get() = listOf(mailDatabases, attachments, remoteImages)
}

internal data class StorageUsageReport(
    val usage: StorageOverview? = null,
    val updatedAtMillis: Long? = null,
    val refreshFailed: Boolean = false,
) {
    fun complete(measurement: StorageOverview, completedAtMillis: Long): StorageUsageReport {
        val localCategories = listOf(StorageCategory.MAIL_DATABASES, StorageCategory.ATTACHMENTS,
            StorageCategory.OFFLINE_MESSAGES, StorageCategory.REMOTE_IMAGES, StorageCategory.RENDERED_MESSAGES)
        // Android may withhold its totals or account in allocated blocks. Those are valid partial reports.
        if (measurement.totalBytes != null && localCategories.all { measurement.categories[it] != null }) {
            return StorageUsageReport(measurement, completedAtMillis)
        }
        // Prefer a newer partial reading only when it still includes all previously readable categories.
        // Keeping the readings together prevents the chart from combining different scans.
        val previous = usage?.takeIf { snapshot ->
            (snapshot.totalBytes != null && measurement.totalBytes == null) || StorageCategory.entries.any {
                snapshot.categories[it] != null && measurement.categories[it] == null
            }
        }
        return copy(usage = previous ?: measurement, refreshFailed = true)
    }
}

/** One screen's refresh requests and last report. Its resumed view owns collection. */
internal class StorageUsageRefresh {
    private val requests = MutableStateFlow(0L)
    private val hidden = MutableStateFlow(false)
    private val collection = Mutex()
    private var report = StorageUsageReport()

    fun setHidden(hidden: Boolean) {
        this.hidden.value = hidden
    }

    fun request(): Boolean {
        if (hidden.value) return false
        requests.update { it + 1 }
        return true
    }

    suspend fun collect(
        cacheRevisions: StateFlow<Long>,
        renderedRevisions: StateFlow<Long> = MutableStateFlow(0L),
        read: suspend () -> StorageOverview,
        updates: (() -> Flow<StorageOverview>)? = null,
        cached: () -> StorageUsageReport? = { null },
        show: (report: StorageUsageReport, calculating: Boolean) -> Unit,
    ) = collection.withLock {
        if (report.usage == null) cached()?.let { report = it }
        data class Stamp(val images: Long, val rendered: Long, val mail: Long, val request: Long)
        combine(cacheRevisions, renderedRevisions, StorageQuotaMaintenance.revisions, requests, hidden) { images, rendered, mail, request, hidden ->
            if (hidden) null else Stamp(images, rendered, mail, request)
        }.collectLatest { stamp ->
            if (stamp == null) return@collectLatest
            val (images, rendered, mail, request) = stamp
            fun isCurrent() = !hidden.value && images == cacheRevisions.value && rendered == renderedRevisions.value &&
                mail == StorageQuotaMaintenance.revisions.value && request == requests.value
            show(report, true)
            var latest: StorageOverview? = null
            val usage = try {
                if (updates == null) {
                    read()
                } else {
                    updates().collect { progress ->
                        latest = progress
                        if (isCurrent() && (report.usage?.breakdownMatchesTotal != true ||
                                progress.hasNewAndroidTotals(report.usage) || progress.breakdownMatchesTotal)) {
                            show(StorageUsageReport(progress), true)
                        }
                    }
                    latest
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                latest
            }
            coroutineContext.ensureActive()
            // A newer state can arrive before combine has dispatched it to collectLatest.
            if (isCurrent()) {
                report = when {
                    usage == null -> report.copy(refreshFailed = true)
                    updates != null && usage.hasNewAndroidTotals(report.usage) ->
                        StorageUsageReport(usage, System.currentTimeMillis(), refreshFailed = !usage.breakdownMatchesTotal)
                    updates != null && report.usage?.breakdownMatchesTotal == true && !usage.breakdownMatchesTotal ->
                        report.copy(refreshFailed = true)
                    else -> report.complete(usage, System.currentTimeMillis())
                }
                show(report, false)
            }
        }
    }
}

internal class StorageUsageReader(
    private val accounts: LegacyAccountManager,
    private val files: StorageFilesProviderFactory,
    private val remoteImages: () -> File,
) {
    suspend fun readLocal(): StorageUsage = measure(null, true)

    suspend fun readForConnection(allowedAccounts: Set<String>, includeSharedCache: Boolean): StorageUsage =
        measure(allowedAccounts, includeSharedCache)

    private suspend fun measure(allowedAccounts: Set<String>?, includeSharedCache: Boolean): StorageUsage =
        withContext(Dispatchers.IO) {
            val roster = available { accounts.findAll().map { it.id } }
            val stores = roster?.let { ids ->
                available {
                    ids.filter { allowedAccounts == null || it.toString() in allowedAccounts }
                        .map(files::createStorageFilesProvider)
                }
            }
            fun covers(ids: Set<String>?) = !allowedAccounts.isNullOrEmpty() && ids == allowedAccounts
            val shared = includeSharedCache && (allowedAccounts == null ||
                (stores != null && covers(roster?.map { it.toString() }?.toSet())))
            val usage = readStorageUsage(stores, if (shared) available(remoteImages) else null)
            if (allowedAccounts != null && usage.remoteImages != null &&
                !covers(available { accounts.findAll().map { it.id.toString() }.toSet() })
            ) usage.copy(remoteImages = null) else usage
        }

    private inline fun <T> available(action: () -> T): T? = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

internal suspend fun readStorageUsage(stores: List<StorageFilesProvider>?, remoteImages: File?): StorageUsage {
    val seenFiles = mutableSetOf<Any>()
    return StorageUsage(
        mailDatabases = stores?.let { accounts ->
            measureFiles(seenFiles) {
                accounts.flatMap { store ->
                    val database = store.databaseForInspection()
                    listOf(database, File("${database.path}-wal"), File("${database.path}-shm"),
                        File("${database.path}-journal"))
                }
            }
        },
        attachments = stores?.let { accounts ->
            measureFiles(seenFiles) { accounts.map { it.attachmentsForInspection() } }
        },
        remoteImages = remoteImages?.let { root -> measureFiles(seenFiles) { listOf(root) } },
    )
}

private suspend fun measureFiles(seenFiles: MutableSet<Any>, getRoots: () -> List<File>): Long? {
    val context = coroutineContext
    val categoryFiles = mutableSetOf<Any>()
    val bytes = StorageBackend.ByteCounter()
    val visitor = object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            context.ensureActive()
            return FileVisitResult.CONTINUE
        }

        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            context.ensureActive()
            if (attrs.isRegularFile) {
                val identity = attrs.fileKey() ?: file.toAbsolutePath().normalize()
                if (identity !in seenFiles && categoryFiles.add(identity)) bytes.add(attrs.size())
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
        val measured = bytes.finish()
        seenFiles.addAll(categoryFiles)
        measured
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
