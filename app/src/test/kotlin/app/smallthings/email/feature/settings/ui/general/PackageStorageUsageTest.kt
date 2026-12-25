package app.smallthings.email.legacy.ui.settings.general

import app.smallthings.email.legacy.mailstore.StorageFilesProvider
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import assertk.assertions.isTrue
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

class PackageStorageUsageTest {
    @get:Rule val temporary = TemporaryFolder()
    private val m = 1024L * 1024

    @Test fun settingsShowsInstallVolumeDataAndKeepsOtherVolumesSeparate() {
        val android = PackageBytes(code = 20 * m, data = 800 * m, cache = 150 * m)
        val quick = settingsStorageOverview(android)
        assertThat(quick.installVolumeTotalBytes).isEqualTo(820 * m)
        assertThat(quick.totalBytes).isEqualTo(800 * m)
        assertThat(quick.cacheBytes).isEqualTo(150 * m)
        assertThat(quick.categorySlices()).isNull()

        val categories = visibleStorageCategories.associateWith {
            when (it) {
                StorageCategory.MAIL_DATABASES -> 300 * m
                StorageCategory.ATTACHMENTS -> 100 * m
                StorageCategory.REMOTE_IMAGES -> 25 * m
                else -> 0L
            }
        }
        val classified = settingsStorageOverview(android, categories, otherVolumes = 50 * m)
        assertThat(classified.totalBytes).isEqualTo(800 * m)
        assertThat(classified.otherVolumesBytes).isEqualTo(50 * m)
        assertThat(classified.unattributedBytes).isEqualTo(375 * m)
        assertThat(classified.categorySlices()?.sum()).isEqualTo(800 * m)
        assertThat(classified.categories[StorageCategory.APP_CODE]).isNull()

        val raced = settingsStorageOverview(android, categories + (StorageCategory.OTHER_CACHE to 200 * m))
        assertThat(raced.totalBytes).isEqualTo(800 * m)
        assertThat(raced.unattributedBytes).isNull()
        assertThat(raced.categorySlices()).isNull()

        val fallback = settingsStorageOverview(null, categories - StorageCategory.ATTACHMENTS)
        assertThat(fallback.totalBytes).isEqualTo(325 * m)
        assertThat(fallback.estimated).isTrue()
        assertThat(fallback.installVolume).isNull()
        assertThat(fallback.categorySlices()).isNull()
    }

    @Test fun packageComparisonAndDataChartUseTheirOwnDenominators() {
        val report = settingsStorageOverview(PackageBytes(400 * m, 400 * m, 90 * m),
            visibleStorageCategories.associateWith { if (it == StorageCategory.OTHER_DATA) 310 * m else 0L })
        assertThat(report.installVolumeTotalBytes).isEqualTo(800 * m)
        assertThat(report.totalBytes).isEqualTo(400 * m)
        assertThat(report.categorySlices()?.sum()).isEqualTo(400 * m)
        assertThat(report.unattributedBytes).isEqualTo(90 * m)
        assertThat(report.categories[StorageCategory.APP_CODE]).isNull()
        assertThat(settingsStorageOverview(PackageBytes(Long.MAX_VALUE, 1, 0)).installVolumeTotalBytes).isNull()
    }

    @Test fun synthetic740MiBIncludesCacheOnlyOnce() {
        val snapshot = reconcileStorage(PackageBytes(40*m, 700*m, 100*m), 30*m, 100*m,
            200*m, 100*m, 60*m, mapOf(StorageCategory.ATTACHMENTS to 80*m))
        assertThat(snapshot.totalBytes).isEqualTo(740*m)
        assertThat(snapshot.categories[StorageCategory.OTHER_CACHE]).isEqualTo(40*m)
        assertThat(snapshot.categories[StorageCategory.OTHER_DATA]).isEqualTo(200*m)
        assertThat(snapshot.eligibleBytes[StorageCategory.ATTACHMENTS]).isEqualTo(80*m)
        assertThat(snapshot.breakdownMatchesTotal).isTrue()
        assertThat(snapshot.categories.values.filterNotNull().sum()).isEqualTo(740*m)
    }

    @Test fun renderedMessagesAreActualBytesDeductedFromOtherCache() {
        val overview = reconcileStorage(PackageBytes(4, 30, 15), 4, 5, 2, 3, 4, emptyMap(), rendered = 7)
        assertThat(overview.categories[StorageCategory.RENDERED_MESSAGES]).isEqualTo(7L)
        assertThat(overview.categories[StorageCategory.OTHER_CACHE]).isEqualTo(4L)
        assertThat(overview.categories.values.filterNotNull().sum()).isEqualTo(34L)
        val raced = reconcileStorage(PackageBytes(4, 30, 10), 4, 5, 2, 3, 4, emptyMap(), rendered = 7)
        assertThat(raced.categories[StorageCategory.OTHER_CACHE]).isNull()
    }

    @Test fun sharedExternalAndInternalVolumeCountsOnceAndMissingSecondaryIsNotZero() {
        val primary = java.util.UUID.randomUUID()
        val external = java.util.UUID.randomUUID()
        val calls = mutableListOf<java.util.UUID>()
        val totals = sumPackageVolumes(listOf(primary, primary, external)) { volume ->
            calls += volume
            if (volume == primary) PackageBytes(20,70,5) else PackageBytes(0,7,2)
        }
        assertThat(totals).isEqualTo(PackageBytes(20,77,7))
        assertThat(calls).isEqualTo(listOf(primary,external))
        assertFailure {
            sumPackageVolumes(listOf(primary,external)) {
                if (it == external) throw SecurityException("test unavailable")
                PackageBytes(20,70,5)
            }
        }.isInstanceOf<SecurityException>()
    }

    @Test fun deniedOrInconsistentPlatformLeavesPartialSnapshotExplicit() {
        val partial = reconcileStorage(null, 15L, null, 3L, 1L, 2L, emptyMap())
        assertThat(partial.estimated).isTrue()
        assertThat(partial.totalBytes).isEqualTo(21L)
        assertThat(partial.categories[StorageCategory.OTHER_DATA]).isNull()
        val raced = reconcileStorage(PackageBytes(1, 30, 10), 1, 25, 6, 1, 11, emptyMap())
        assertThat(raced.totalBytes).isEqualTo(31L)
        assertThat(raced.breakdownMatchesTotal).isFalse()
        assertThat(raced.categories[StorageCategory.OTHER_CACHE]).isNull()
        assertThat(raced.categories[StorageCategory.OTHER_DATA]).isNull()
    }

    @Test fun protectedGroupPagesShowKnownFilesOnlyWithoutOpeningContents(): Unit = runBlocking {
        val cache = temporary.newFolder()
        val data = temporary.newFolder()
        repeat(43) { cache.resolve("body$it.tmp").writeBytes(ByteArray(1)) }
        cache.resolve("unknown-private-name").writeText("fixture")
        cache.resolve("attachment776.tmp").writeBytes(ByteArray(2))
        cache.resolve("temp").apply { mkdir() }.resolve("complete-attachment-1133").writeBytes(ByteArray(2))
        Files.createSymbolicLink(cache.resolve("body999.tmp").toPath(), data.toPath())
        data.resolve("email-sync-debug.txt").writeText("never returned as content")
        data.resolve("credentials").writeText("fixture")
        val browser = ProtectedStorageFiles(cache, data, Int::toString)
        val first = browser.page(StorageCategory.OTHER_CACHE, ProtectedStorageFiles.CACHE, null)
        val last = browser.page(StorageCategory.OTHER_CACHE, ProtectedStorageFiles.CACHE, first.next)
        assertThat(first.items.size).isEqualTo(40)
        assertThat(last.items.size).isEqualTo(5)
        assertThat(last.next).isNull()
        assertThat((first.items + last.items).distinctBy { it.id }.size).isEqualTo(45)
        val logs = browser.page(StorageCategory.OTHER_DATA, ProtectedStorageFiles.DATA, null)
        assertThat(logs.items.single().label).isEqualTo(app.smallthings.email.android.R.string.storage_files_sync_debug.toString())
        assertThat(logs.items.single().removable).isFalse()
        assertFailure { browser.page(StorageCategory.OTHER_DATA, "../other", null) }.isInstanceOf<IllegalArgumentException>()
    }

    @Test fun expiredPreviewTargetRemovesOnlyTheOldestEligibleUnpublishedCopy() = runBlocking {
        val cache = temporary.newFolder()
        val previews = cache.resolve("temp").apply { check(mkdir()) }
        val old = System.currentTimeMillis() - 7 * 24 * 60 * 60 * 1000L
        val oldest = previews.resolve("attachment-100.pending").apply {
            writeBytes(ByteArray(8))
            check(setLastModified(old - 1000))
        }
        val second = previews.resolve("attachment-200.pending").apply {
            writeBytes(ByteArray(7))
            check(setLastModified(old))
        }
        val published = previews.resolve("complete-attachment-100").apply {
            writeBytes(ByteArray(18))
            check(setLastModified(old))
        }
        val activeAge = previews.resolve("attachment-300.pending").apply { writeBytes(ByteArray(13)) }
        val quota = TemporaryPreviewQuota(cache)
        val category = StorageCategory.OTHER_CACHE
        val planned = quota.plan(category, limit = 1, targetBytes = 7)
        assertThat(planned.eligibleBytes).isEqualTo(15L)
        assertThat(planned.candidates.single().label).isEqualTo(oldest.name)
        assertThat(quota.remove(category, planned.candidates.single().id) { false }).isFalse()
        assertThat(oldest.isFile).isTrue()

        StorageQuotaReconciler(quota::plan, quota::remove).trim(category, targetBytes = 7) { true }
        assertThat(oldest.exists()).isFalse()
        assertThat(second.isFile).isTrue()
        assertThat(published.isFile).isTrue()
        assertThat(activeAge.isFile).isTrue()
        assertThat(quota.plan(category, limit = 1, targetBytes = 7)).isEqualTo(MailQuotaPlan(7, emptyList()))
    }

    @Test fun ownedGroupMeasurementDeduplicatesHardLinksAndExcludesRemoteImageGroup() = runBlocking {
        val root = temporary.newFolder()
        val file = root.resolve("one").apply { writeBytes(ByteArray(7)) }
        Files.createLink(root.resolve("two").toPath(), file.toPath())
        val images = root.resolve("remote").apply { mkdir() }
        images.resolve("image").writeBytes(ByteArray(11))
        Files.createSymbolicLink(root.resolve("alias").toPath(), images.toPath())
        assertThat(measureLocalFiles(listOf(root), images)).isEqualTo(7L)
        val layouts = root.resolve("layouts").apply { mkdir() }
        layouts.resolve("layout").writeBytes(ByteArray(13))
        assertThat(measureLocalFiles(listOf(root), images, layouts)).isEqualTo(7L)
        assertThat(measureLocalFiles(listOf(root))).isEqualTo(31L)
        assertThat(measureLocalFiles(listOf(root.resolve("missing")))).isEqualTo(0L)
    }
}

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
