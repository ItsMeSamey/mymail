package app.smallthings.email.feature.mcp.backend

import android.content.ComponentCallbacks2
import assertk.assertThat
import assertk.assertions.isEqualTo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AttachmentSnapshotCacheTest {
    @Test
    fun idleExpiryReleasesEachPayloadWithoutAnotherRead() = runTest {
        val cache = AttachmentSnapshotCache(backgroundScope) { testScheduler.currentTime }
        val maxBytes = MailAttachmentLimits.MAX_READ_BYTES
        cache.getOrLoad(key(1)) { snapshot(maxBytes) }
        runCurrent()
        advanceTimeBy(60_000)
        val second = cache.getOrLoad(key(2)) { snapshot(maxBytes) }
        assertThat(cache.retainedBytes).isEqualTo(2 * maxBytes)

        // A valid page remains usable while earlier idle bytes are released at their original deadline.
        advanceTimeBy(59_999)
        cache.getOrLoad(key(1)) { error("live entry was discarded") }
        advanceTimeBy(1)
        runCurrent()
        assertThat(cache.retainedBytes).isEqualTo(maxBytes)
        assertThat(second.page(maxBytes - 1, 1).bytes.single()).isEqualTo(42.toByte())
        advanceTimeBy(60_000)
        runCurrent()
        assertThat(cache.retainedBytes).isEqualTo(0)
    }

    @Test
    fun memoryPressureDuringLoadLetsActiveReadFinishWithoutRepopulatingTheCache() {
        val cache = AttachmentSnapshotCache { 0 }
        cache.getOrLoad(key(1)) { snapshot(128) }
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val read = FutureTask {
            cache.getOrLoad(key(2)) {
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                snapshot(64)
            }
        }
        Thread(read).start()
        try {
            check(started.await(5, TimeUnit.SECONDS))
            cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertThat(cache.retainedBytes).isEqualTo(0)
        } finally {
            release.countDown()
        }
        assertThat(read.get(5, TimeUnit.SECONDS).page(0, 1).bytes.single()).isEqualTo(42.toByte())
        assertThat(cache.retainedBytes).isEqualTo(0)
        cache.getOrLoad(key(2)) { snapshot(32) }
        assertThat(cache.retainedBytes).isEqualTo(32)
    }

    @Test
    fun capacityReplacementAndFreshProcessKeepOnlyTheirOwnIdentities() {
        val cache = AttachmentSnapshotCache { 0 }
        cache.getOrLoad(key(1)) { snapshot(8) }
        cache.getOrLoad(key(2)) { snapshot(16) }
        cache.getOrLoad(key(3)) { snapshot(32) }
        assertThat(cache.retainedBytes).isEqualTo(48)
        cache.getOrLoad(key(2).copy(payloadRevision = AttachmentPayloadRevision.Memory("replacement"))) { snapshot(4) }
        assertThat(cache.retainedBytes).isEqualTo(36)
        val restarted = AttachmentSnapshotCache { 0 }
        assertThat(restarted.retainedBytes).isEqualTo(0)
    }

    private fun key(message: Long) = AttachmentSnapshotKey(
        locator = AttachmentSnapshotLocator(MailKey("fixture", 1, message), "revision", 0),
        partId = message,
        metadata = MailAttachment(null, "application/octet-stream", null),
        encoding = "binary",
        payloadRevision = AttachmentPayloadRevision.Memory("original"),
    )

    private fun snapshot(size: Int) = AttachmentSnapshot(
        MailAttachment(null, "application/octet-stream", size.toLong()),
        ByteArray(size) { 42 },
    )
}
