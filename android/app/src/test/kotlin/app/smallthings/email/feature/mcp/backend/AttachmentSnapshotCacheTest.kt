package app.smallthings.email.feature.mcp.backend

import android.content.ComponentCallbacks2
import assertk.assertThat
import assertk.assertions.isEqualTo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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

    @Test
    fun reentrantLoadsCannotPublishAThirdSnapshot() {
        val cache = AttachmentSnapshotCache { 0 }
        val active = cache.getOrLoad(key(1)) {
            cache.getOrLoad(key(2)) { snapshot(20) }
            cache.getOrLoad(key(3)) { snapshot(30) }
            snapshot(10)
        }
        assertThat(active.size).isEqualTo(10)
        assertThat(cache.retainedBytes).isEqualTo(40)
        cache.getOrLoad(key(3)) { error("newest nested entry was discarded") }
    }

    @Test
    fun aHitPromotesBeforeChoosingTheNextEviction() {
        val cache = AttachmentSnapshotCache { 0 }
        cache.getOrLoad(key(1)) { snapshot(8) }
        cache.getOrLoad(key(2)) { snapshot(16) }
        cache.getOrLoad(key(1)) { error("live entry was discarded") }
        cache.getOrLoad(key(3)) { snapshot(32) }
        assertThat(cache.retainedBytes).isEqualTo(40)
        cache.getOrLoad(key(1)) { error("LRU promotion did not survive the miss") }
    }

    @Test
    fun staleOuterRevisionDoesNotEvictAnUnrelatedSnapshot() {
        val cache = AttachmentSnapshotCache { 0 }
        val original = key(1)
        val revised = original.copy(payloadRevision = AttachmentPayloadRevision.Memory("revision-two"))
        val active = cache.getOrLoad(original) {
            cache.getOrLoad(key(2)) { snapshot(20) }
            cache.getOrLoad(revised) { snapshot(30) }
            snapshot(10)
        }
        assertThat(active.size).isEqualTo(10)
        assertThat(cache.retainedBytes).isEqualTo(50)
        cache.getOrLoad(revised) { error("later revision was discarded") }
        cache.getOrLoad(key(2)) { error("an unrelated body was evicted by the stale outer load") }
    }

    @Test
    fun inlineExpiryCannotLeaveACompletedJobInstalled() = runTest {
        var reads = 0
        val inlineScope = backgroundScope + UnconfinedTestDispatcher(testScheduler)
        val cache = AttachmentSnapshotCache(inlineScope) {
            testScheduler.currentTime + if (++reads >= 3) 120_000L else 0L
        }
        cache.getOrLoad(key(1)) { snapshot(8) }
        assertThat(cache.retainedBytes).isEqualTo(0)

        cache.getOrLoad(key(2)) { snapshot(16) }
        assertThat(cache.retainedBytes).isEqualTo(16)
        advanceTimeBy(120_000)
        runCurrent()
        assertThat(cache.retainedBytes).isEqualTo(0)
    }

    @Test
    fun detachedExpiryCannotPruneAReentrantReplacement() = runTest {
        var reads = 0
        lateinit var cache: AttachmentSnapshotCache
        val inlineScope = backgroundScope + UnconfinedTestDispatcher(testScheduler)
        cache = AttachmentSnapshotCache(inlineScope) {
            if (++reads == 3) {
                cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
                cache.getOrLoad(key(2)) { snapshot(16) }
                120_000L
            } else {
                testScheduler.currentTime
            }
        }
        cache.getOrLoad(key(1)) { snapshot(8) }
        assertThat(cache.retainedBytes).isEqualTo(16)
        advanceTimeBy(120_000)
        runCurrent()
        assertThat(cache.retainedBytes).isEqualTo(0)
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

class MailSearchPlanTest {
    @Test
    fun onlyPositionalArgumentsCarryLiteralSearchValuesInStableOrder() {
        val text = """%_\Aa😀'"""
        val query = MailQuery(folderId = 12, text = text, beforeId = 98, limit = 4)
        val scope = MailSearchPlan.scope(query)
        val args = MailSearchPlan.arguments(scope, query)

        assertContentEquals(arrayOf("12", "98", """%\%\_\\Aa😀'%""", """%\%\_\\Aa😀'%""",
            """%\%\_\\Aa😀'%""", """%\%\_\\Aa😀'%"""), args)
        assertEquals(6, MailSearchPlan.condition(scope).count { it == '?' })
        assertFalse(MailSearchPlan.condition(scope).contains(text))
        assertEquals("messages.id DESC LIMIT 5", MailSearchPlan.order(query.limit))
    }

    @Test
    fun emptyTextAndMissingFiltersBindNothingAndBoundaryLengthsRemainStrict() {
        val empty = MailQuery(text = "")
        assertEquals("1 = 1", MailSearchPlan.condition(MailSearchPlan.scope(empty)))
        assertTrue(MailSearchPlan.arguments(MailSearchPlan.scope(empty), empty).isEmpty())
        assertTrue(MailSearchPlan.admits(empty, 512L))
        assertFalse(MailSearchPlan.admits(empty, 513L))
        assertFalse(MailSearchPlan.admits(empty.copy(beforeId = 0), 512L))
        assertFalse(MailSearchPlan.admits(empty.copy(limit = 51), 0L))
        assertEquals(4L, MailTextPages.strictUtf8Size("😀"))
        kotlin.test.assertFailsWith<MailBackendException> { MailTextPages.strictUtf8Size("\uD800") }
    }
}
