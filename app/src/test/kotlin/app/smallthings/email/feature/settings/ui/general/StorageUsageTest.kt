package app.smallthings.email.legacy.ui.settings.general

import app.smallthings.email.legacy.mailstore.StorageFilesProvider
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class StorageUsageTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun countsDatabaseSidecarsAndNestedFilesInTheirOwnCategories() {
        val first = newStore("first")
        val second = newStore("second")
        first.getDatabaseFile().writeBytes(ByteArray(19))
        second.getDatabaseFile().writeBytes(ByteArray(23))
        temp.newFile("first.db-wal").writeBytes(ByteArray(7))
        temp.newFile("first.db-shm").writeBytes(ByteArray(11))
        temp.newFile("second.db-journal").writeBytes(ByteArray(13))
        val attachments = temp.newFolder("first.db_att", "nested")
        File(attachments, "1").writeBytes(ByteArray(31))
        val remoteImages = temp.newFolder("reader-images-v1")
        File(remoteImages, "image").writeBytes(ByteArray(17))
        temp.newFile("unrelated.db").writeBytes(ByteArray(101))

        val usage = runBlocking { readStorageUsage(listOf(first, second), remoteImages) }

        assertEquals(StorageUsage(mailDatabases = 73, attachments = 31, remoteImages = 17), usage)
    }

    @Test
    fun absentStorageCountsAsZeroWithoutCreatingFiles() {
        val store = newStore("inactive")
        val missingCache = File(temp.root, "reader-images-v1")

        val usage = runBlocking { readStorageUsage(listOf(store), missingCache) }

        assertEquals(StorageUsage(mailDatabases = 0, attachments = 0, remoteImages = 0), usage)
        assertEquals(emptyList<String>(), temp.root.list()?.toList())
    }

    @Test
    fun countsRepeatedRootsAndPhysicalFilesOnlyOnce() {
        val store = newStore("first")
        store.getDatabaseFile().writeBytes(ByteArray(19))
        val attachments = temp.newFolder("first.db_att")
        File(attachments, "attachment").writeBytes(ByteArray(31))
        val remoteImages = temp.newFolder("reader-images-v1")
        Files.createLink(File(remoteImages, "hard-link").toPath(), File(attachments, "attachment").toPath())
        Files.createSymbolicLink(File(remoteImages, "symbolic-link").toPath(), attachments.toPath())
        File(remoteImages, "image").writeBytes(ByteArray(17))

        val usage = runBlocking { readStorageUsage(listOf(store, store), remoteImages) }

        assertEquals(StorageUsage(mailDatabases = 19, attachments = 31, remoteImages = 17), usage)
    }

    @Test
    fun providerFailurePreservesMeasurementsForOtherCategories() {
        val workingStore = newStore("first")
        workingStore.getDatabaseFile().writeBytes(ByteArray(19))
        val store = object : StorageFilesProvider by workingStore {
            override fun getAttachmentDirectory(): File = throw IOException("Unavailable attachment directory")
        }
        val remoteImages = temp.newFolder("reader-images-v1")
        File(remoteImages, "image").writeBytes(ByteArray(17))

        val usage = runBlocking { readStorageUsage(listOf(store), remoteImages) }

        assertEquals(StorageUsage(mailDatabases = 19, attachments = null, remoteImages = 17), usage)
    }

    @Test
    fun decoratedDatabaseFailureKeepsReadableEmptyAttachmentsAndImages() {
        val workingStore = newStore("empty")
        workingStore.getDatabaseFile().writeBytes(ByteArray(7))
        check(workingStore.getAttachmentDirectory().mkdir())
        val images = temp.newFolder("empty-images")
        val store = object : StorageFilesProvider by workingStore {
            override fun getDatabaseFile(): File = throw IOException("Database path unavailable")
        }
        assertEquals(StorageUsage(null, 0, 0), runBlocking { readStorageUsage(listOf(store), images) })
        assertEquals(StorageUsage(7, 0, 0), runBlocking { readStorageUsage(listOf(workingStore), images) })
    }

    @Test
    fun failedRefreshKeepsTheLastCompleteSnapshotAndTimestampUntilRetrySucceeds() {
        val original = syntheticOverview(19, 31, 17)
        val first = StorageUsageReport().complete(original, completedAtMillis = 100)
        val failed = first.complete(syntheticOverview(20, null, 23), completedAtMillis = 200)
        assertEquals(original, failed.usage)
        assertEquals(100L, checkNotNull(failed.updatedAtMillis))
        assertTrue(failed.refreshFailed)

        val retry = syntheticOverview(20, 32, 23)
        assertEquals(StorageUsageReport(retry, 300), failed.complete(retry, completedAtMillis = 300))
    }

    @Test
    fun initialPartialScanShowsReadableCategoriesWithoutASuccessTimestamp() {
        val partial = syntheticOverview(null, null, 17)
        val first = StorageUsageReport().complete(partial, completedAtMillis = 100)
        assertEquals(partial, first.usage)
        assertNull(first.updatedAtMillis)
        assertTrue(first.refreshFailed)

        val improved = syntheticOverview(19, null, 20)
        val second = first.complete(improved, completedAtMillis = 200)
        assertEquals(StorageUsageReport(improved, refreshFailed = true), second)

        val failed = second.complete(syntheticOverview(21, 32, null), completedAtMillis = 300)
        assertEquals(second, failed)
    }

    @Test
    fun rapidRefreshAndQuotaChangeSupersedeAnInFlightScan() = runTest {
        val refresh = StorageUsageRefresh()
        val revisions = MutableStateFlow(0L)
        val scans = mutableListOf<CompletableDeferred<StorageOverview>>()
        val completed = mutableListOf<StorageUsageReport>()
        var active = 0
        backgroundScope.launch {
            refresh.collect(revisions, read = {
                assertEquals(0, active)
                active++
                val scan = CompletableDeferred<StorageOverview>().also { scans.add(it) }
                try {
                    scan.await()
                } finally {
                    active--
                }
            }) { report, calculating -> if (!calculating) completed += report }
        }

        runCurrent()
        assertEquals(1, scans.size)
        repeat(3) { assertTrue(refresh.request()) }
        runCurrent()
        assertEquals(2, scans.size)
        revisions.value++
        runCurrent()
        assertEquals(3, scans.size)

        val superseded = syntheticOverview(1, 2, 3)
        scans[0].complete(superseded)
        scans[1].complete(superseded)
        runCurrent()
        assertTrue(completed.isEmpty())

        val latest = syntheticOverview(10, 20, 30)
        scans.last().complete(latest)
        runCurrent()
        assertEquals(latest, completed.single().usage)
        assertNotNull(completed.single().updatedAtMillis)
    }

    @Test
    fun platformTotalArrivesFirstAndOldChartOnlySurvivesWhenTotalsMatch() = runTest {
        val refresh = StorageUsageRefresh()
        val revisions = MutableStateFlow(0L)
        val shown = mutableListOf<Pair<StorageUsageReport, Boolean>>()
        val platform = settingsStorageOverview(PackageBytes(code = 20, data = 800, cache = 100))
        val whole = settingsStorageOverview(
            PackageBytes(code = 20, data = 800, cache = 100),
            visibleStorageCategories.associateWith { if (it == StorageCategory.MAIL_DATABASES) 400L else 0L },
        )
        val finish = CompletableDeferred<Unit>()
        var calls = 0
        backgroundScope.launch {
            refresh.collect(revisions, read = { error("Expected progressive read") }, updates = {
                flow {
                    when (calls++) {
                        0 -> {
                            emit(platform)
                            finish.await()
                            emit(whole)
                        }
                        1 -> emit(platform)
                        2 -> emit(settingsStorageOverview(PackageBytes(code = 25, data = 800, cache = 100)))
                        else -> emit(settingsStorageOverview(PackageBytes(code = 25, data = 900, cache = 100)))
                    }
                }
            }) { report, calculating -> shown += report to calculating }
        }
        runCurrent()
        assertEquals(platform, shown.last().first.usage)
        assertTrue(shown.last().second)
        finish.complete(Unit)
        runCurrent()
        assertEquals(whole, shown.last().first.usage)
        val timestamp = shown.last().first.updatedAtMillis
        assertTrue(refresh.request())
        runCurrent()
        assertFalse(shown.last().second)
        assertTrue(shown.last().first.refreshFailed)
        assertEquals(whole, shown.last().first.usage)
        assertEquals(timestamp, shown.last().first.updatedAtMillis)
        assertTrue(refresh.request())
        runCurrent()
        assertEquals(825L, shown.last().first.usage?.installVolumeTotalBytes)
        assertNull(shown.last().first.usage?.categorySlices())
        assertTrue(refresh.request())
        runCurrent()
        assertEquals(900L, shown.last().first.usage?.totalBytes)
        assertNull(shown.last().first.usage?.categorySlices())
        assertTrue(shown.last().first.refreshFailed)
    }

    @Test
    fun hiddenAndRetiredCollectorsStopReadingAndResumeWithAFreshScan() = runTest {
        val refresh = StorageUsageRefresh()
        val revisions = MutableStateFlow(0L)
        val scans = mutableListOf<CompletableDeferred<StorageOverview>>()
        val completed = mutableListOf<StorageUsageReport>()
        fun collect() = backgroundScope.launch {
            refresh.collect(revisions, read = {
                CompletableDeferred<StorageOverview>().also { scans.add(it) }.await()
            }) { report, calculating -> if (!calculating) completed += report }
        }

        val first = collect()
        runCurrent()
        assertEquals(1, scans.size)
        refresh.setHidden(true)
        assertFalse(refresh.request())
        revisions.value++
        runCurrent()
        scans[0].complete(syntheticOverview(1, 2, 3))
        runCurrent()
        assertEquals(1, scans.size)
        assertTrue(completed.isEmpty())

        refresh.setHidden(false)
        runCurrent()
        assertEquals(2, scans.size)
        first.cancelAndJoin()
        revisions.value++
        scans[1].complete(syntheticOverview(4, 5, 6))
        runCurrent()
        assertEquals(2, scans.size)
        assertTrue(completed.isEmpty())

        collect()
        runCurrent()
        assertEquals(3, scans.size)
        val fresh = syntheticOverview(7, 8, 9)
        scans[2].complete(fresh)
        runCurrent()
        assertEquals(fresh, completed.single().usage)
    }

    private fun newStore(name: String): StorageFilesProvider = object : StorageFilesProvider {
        override fun getDatabaseFile() = File(temp.root, "$name.db")
        override fun getAttachmentDirectory() = File(temp.root, "$name.db_att")
    }
}
