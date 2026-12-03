package app.smallthings.email.legacy.ui.settings.general

import app.smallthings.email.core.preference.network.NetworkSettings
import app.smallthings.email.core.preference.network.NetworkSettingsPreferenceManager
import app.smallthings.email.core.preference.network.StorageLimitKey
import app.smallthings.email.core.preference.network.StorageLimits
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StorageQuotaMaintenanceTest {
    private val attachments = StorageCategory.ATTACHMENTS

    @Test fun onlyCommittedStorageChangesInvalidateUsage() = runTest {
        val initial = StorageQuotaMaintenance.revisions.value
        StorageQuotaMaintenance.whileOpeningAttachment {
            assertThat(StorageQuotaMaintenance.revisions.value).isEqualTo(initial)
            assertThat(StorageQuotaMaintenance.removeWhileIdle { true }).isFalse()
        }
        assertThat(StorageQuotaMaintenance.revisions.value).isEqualTo(initial)
        StorageQuotaMaintenance.downloaded()
        assertThat(StorageQuotaMaintenance.revisions.value).isEqualTo(initial + 1)
        assertThat(StorageQuotaMaintenance.removeWhileIdle { false }).isFalse()
        assertThat(StorageQuotaMaintenance.revisions.value).isEqualTo(initial + 1)
        assertThat(StorageQuotaMaintenance.removeWhileIdle { true }).isTrue()
        assertThat(StorageQuotaMaintenance.revisions.value).isEqualTo(initial + 2)
    }

    @Test fun disabledTargetsDoNoAccountingAndAFailedOwnerRetriesOnWrite() = runTest {
        val config = MutableStateFlow(NetworkSettings())
        val prefs = object : NetworkSettingsPreferenceManager {
            override fun getConfig() = config.value
            override fun getConfigFlow() = config
            override fun save(config: NetworkSettings): Unit = error("unused")
        }
        val visited = mutableListOf<StorageCategory>()
        var resolutions = 0
        val owner = object : MailPartQuotaStore {
            override suspend fun plan(category: StorageCategory, limit: Int, targetBytes: Long): MailQuotaPlan {
                assertThat(targetBytes).isEqualTo(64 * StorageLimits.BYTES_PER_MIB)
                visited += category
                return MailQuotaPlan(0, emptyList())
            }

            override suspend fun remove(category: StorageCategory, id: String, stillAllowed: () -> Boolean): Boolean =
                error("No candidate was offered")
        }
        val job = StorageQuotaMaintenance.start(backgroundScope, { prefs }, StandardTestDispatcher(testScheduler)) {
            resolutions++
            if (resolutions == 1) error("Synthetic unavailable store")
            owner
        }
        runCurrent()
        StorageQuotaMaintenance.downloaded()
        advanceTimeBy(501)
        assertThat(resolutions).isEqualTo(0)
        config.value = NetworkSettings(storageLimits = StorageLimits().withValue(StorageLimitKey.ATTACHMENTS, 64))
        advanceTimeBy(501)
        assertThat(resolutions).isEqualTo(1)
        StorageQuotaMaintenance.downloaded()
        advanceTimeBy(501)
        assertThat(visited).isEqualTo(listOf(attachments))
        config.value = NetworkSettings()
        runCurrent()
        StorageQuotaMaintenance.downloaded()
        advanceTimeBy(501)
        assertThat(resolutions).isEqualTo(2)
        job.cancel()
    }

    @Test fun targetUsesEligibleBytesOnlyAndStopsWhenChangedDuringEviction() = runTest {
        var allowed = true
        val removed = mutableListOf<String>()
        val candidates = listOf("one", "two", "three").map { StorageItem(it, it, null, 6, true) }
        val subject = StorageQuotaReconciler(
            plan = { _, _, _ -> MailQuotaPlan(18, candidates) },
            remove = { _, id, gate ->
                if (id == "two") allowed = false
                gate().also { if (it) removed += id }
            },
        )
        subject.trim(attachments, 6) { allowed }
        assertThat(removed).isEqualTo(listOf("one"))
        assertThat(allowed).isFalse()
    }

    @Test fun quotaCommitAndConsumerAdmissionAreOrdered() = runTest {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var reading = false
        val eviction = launch {
            StorageQuotaMaintenance.removeWhileIdle {
                started.complete(Unit)
                finish.await()
                true
            }
        }
        started.await()
        val consumer = launch {
            StorageQuotaMaintenance.whileOpeningAttachment {
                reading = true
                assertThat(StorageQuotaMaintenance.removeWhileIdle { error("Reader owns source") }).isFalse()
            }
        }
        runCurrent()
        assertThat(reading).isFalse()
        finish.complete(Unit)
        eviction.join()
        consumer.join()
        assertThat(reading).isTrue()
    }

    @Test fun oneOversizeEntryCanMeetTargetWithoutEvictingOthers() = runTest {
        val candidates = listOf(StorageItem("old", "", null, 100, true), StorageItem("recent", "", null, 12, true))
        val removed = mutableListOf<String>()
        val subject = StorageQuotaReconciler(
            plan = { _, _, _ -> MailQuotaPlan(112, candidates) },
            remove = { _, id, _ -> removed.add(id) },
        )
        subject.trim(attachments, 64) { true }
        assertThat(removed).isEqualTo(listOf("old"))
    }
}
