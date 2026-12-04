package app.smallthings.email.legacy.ui.settings.general

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isTrue
import assertk.assertions.isNull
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
