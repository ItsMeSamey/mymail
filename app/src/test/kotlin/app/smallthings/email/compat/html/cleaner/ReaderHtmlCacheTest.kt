package app.smallthings.email.compat.html.cleaner

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderHtmlCacheTest {
    private val policy = HtmlDisplayPolicy("<meta name='viewport'>", "<style>.generated {}</style>", listOf("reader"))

    @Test fun exactContentIdentityAndDisplayPolicyControlReuse() {
        val cache = ReaderHtmlCache()
        var calls = 0
        fun read(account: String, input: String, folder: Long = 7, uid: String = "same", generated: Boolean = false,
            display: HtmlDisplayPolicy = policy): String {
            val owner = checkNotNull(cache.message(account, folder, 5, uid))
            return cache.render(owner, input, display, generated) { "render-${++calls}" }
        }
        val first = read("A", "first")
        assertSame(first, read("A", "first"))
        assertEquals("render-2", read("A", "replacement"))
        assertEquals("render-3", read("B", "first"))
        assertEquals("render-4", read("A", "first", folder = 8))
        assertEquals("render-5", read("A", "first", uid = "new"))
        assertEquals("render-6", read("A", "first", generated = true))
        assertEquals("render-7", read("A", "first", display = policy.copy(head = "<style>.new {}</style>")))
        assertEquals("render-8", read("A", "first"))
    }

    @Test fun selectedEnvelopeDoesNotWaitForAnOptionalSanitizerAlreadyPreparingItsBody() {
        val cache = ReaderHtmlCache()
        val owner = checkNotNull(cache.message("A", 1, 2, "selected"))
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val initial = worker.submit<String?> {
                cache.prepareDocument(owner, "receipt", policy, false, { true }) {
                    started.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    "Prepared receipt"
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val selected = owner.forSelectedPreparation { true }
            assertEquals("Selected receipt", cache.render(selected, "receipt", policy, false) { "Selected receipt" })
            assertEquals(1L, release.count)
            release.countDown()
            val html = initial.get(5, TimeUnit.SECONDS)
            assertSame(html, cache.render(selected, "receipt", policy, false) { error("cache miss") })
        } finally {
            release.countDown()
            worker.shutdownNow()
        }
    }

    @Test fun selectedWorkerUsesItsOwnDisplayPolicyAndRetiresStaleOrOversizeFallbacks() {
        val cache = ReaderHtmlCache()
        val owner = checkNotNull(cache.message("A", 1, 2, "selected"))
        val old = cache.render(owner, "receipt", policy, false) { "Original colors" }
        val current = AtomicBoolean(true)
        val selected = owner.forSelectedPreparation(current::get)
        val dark = policy.copy(head = "<style>.dark {}</style>")
        assertEquals("Dark selection", cache.render(selected, "receipt", dark, false) { "Dark selection" })
        assertSame(old, cache.render(owner, "receipt", policy, false) { error("Existing display cache was replaced") })
        val oversize = runCatching { cache.render(selected, "a".repeat(16_385), dark, false) { error("Above bound") } }
        assertTrue(oversize.exceptionOrNull() is java.util.concurrent.CancellationException)
        val cancelled = runCatching {
            cache.render(selected, "receipt", dark, false) { current.set(false); "Retired selection" }
        }
        assertTrue(cancelled.exceptionOrNull() is java.util.concurrent.CancellationException)
        val stale = runCatching { cache.render(selected, "receipt", dark, false) { error("Stale render") } }
        assertTrue(stale.exceptionOrNull() is java.util.concurrent.CancellationException)
    }

    @Test fun passiveLookupDoesNotAdmitMissesOrReorderSelectedEntries() {
        val cache = ReaderHtmlCache(maxEntries = 2)
        val owner = checkNotNull(cache.message("A", 1, 2, "target"))
        val other = checkNotNull(cache.message("B", 1, 2, "target"))
        val first = cache.render(owner, "first", policy, false) { "first HTML" }
        val second = cache.render(owner, "second", policy, false) { "second HTML" }
        assertSame(first, cache.peekDocument(owner, "first", policy, generated = false))
        assertNull(cache.peekDocument(other, "first", policy, generated = false))
        assertNull(cache.peekDocument(owner, "first", policy.copy(classes = listOf("changed")), generated = false))
        assertNull(cache.peekDocument(owner, "fresh", policy, generated = false))
        cache.render(owner, "fresh", policy, false) { "fresh HTML" }
        assertNull(cache.peekDocument(owner, "first", policy, generated = false))
        assertSame(second, cache.peekDocument(owner, "second", policy, generated = false))
        cache.clear()
        assertNull(cache.peekDocument(owner, "second", policy, generated = false))
    }

    @Test fun passiveGeneratedBodyReusesTouchPreparationWithoutAdmittingColdDocuments() {
        val cache = ReaderHtmlCache()
        val owner = checkNotNull(cache.message("A", 1, 2, "meeting"))
        val processor = HtmlProcessor(setOf("reader"), object : HtmlHeadPrefixProvider {
            override val headHtml = "<style>p { margin: 0 }</style>"
            override val headPrefixHtml = "<style>.generated { margin: 0 }</style>"
        })
        val html = "<p>Meeting notes and next steps</p>"
        val plain = checkNotNull(processor.prepareReaderDocumentForDisplay(html, true, owner) { true })
        assertSame(plain, processor.passiveReaderDocumentForDisplay(html, true, owner) { true })
        assertFalse(plain === processor.passiveReaderDocumentForDisplay(html, false, owner) { true })
        val cold = checkNotNull(cache.message("A", 1, 3, "summary"))
        val preview = checkNotNull(processor.passiveReaderDocumentForDisplay(html, true, cold) { true })
        val selected = processor.processForDisplay(html, true, cold)
        assertEquals(selected, preview)
        assertFalse(selected === preview)
        cache.removeAccount("A")
        assertNull(processor.passiveReaderDocumentForDisplay(html, true, owner) { true })
        val replaced = checkNotNull(cache.message("A", 1, 2, "meeting"))
        assertFalse(plain === processor.passiveReaderDocumentForDisplay(html, true, replaced) { true })
    }

    @Test fun entryAndByteLimitsEvictAndOversizedInputsBypass() {
        val cache = ReaderHtmlCache(maxEntries = 2, maxBytes = 1400)
        val owner = checkNotNull(cache.message("A", 1, 1, "U"))
        var calls = 0
        fun read(key: String, size: Int = 2) = cache.render(owner, key, policy, false) {
            calls++
            "x".repeat(size)
        }
        read("a")
        read("b")
        read("a")
        read("c")
        read("b")
        assertEquals(4, calls)
        read("large", 400)
        read("a")
        assertEquals(6, calls)
        read("oversized", 1000)
        read("oversized", 1000)
        read("huge input".repeat(30000))
        read("huge input".repeat(30000))
        assertEquals(10, calls)
    }

    @Test fun deletionAndTrimRetireInFlightAndOldLeases() {
        val cache = ReaderHtmlCache()
        val worker = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val beforeDatabaseRead = cache.currentGeneration()
        val old = checkNotNull(cache.message("A", 1, 1, "same"))
        try {
            val interrupted = worker.submit<String> {
                cache.render(old, "body", policy, false) {
                    entered.countDown()
                    check(finish.await(5, TimeUnit.SECONDS))
                    "old entry"
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            cache.removeAccount("A")
            assertNull(cache.messageAtGeneration(beforeDatabaseRead, "A", 1, 1, "same"))
            val fresh = checkNotNull(cache.message("A", 1, 1, "same"))
            assertEquals("new", cache.render(fresh, "body", policy, false) { "new" })
            finish.countDown()
            assertEquals("old entry", interrupted.get(5, TimeUnit.SECONDS))
            assertEquals("new", cache.render(fresh, "body", policy, false) { "wrong" })
            assertEquals("uncached", cache.render(old, "body", policy, false) { "uncached" })
            cache.clear()
            assertEquals("uncached again", cache.render(fresh, "body", policy, false) { "uncached again" })
        } finally {
            finish.countDown()
            worker.shutdownNow()
        }
    }

    @Test fun concurrentWorkersShareOnePreparationAndAFailedRenderCanRetry() {
        val cache = ReaderHtmlCache()
        val owner = checkNotNull(cache.message("A", 1, 1, "m"))
        val workers = Executors.newFixedThreadPool(2)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        fun read() = cache.render(owner, "html", policy, false) {
            calls.incrementAndGet()
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            "one render"
        }
        try {
            val first = workers.submit<String> { read() }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val second = workers.submit<String> { read() }
            release.countDown()
            assertSame(first.get(5, TimeUnit.SECONDS), second.get(5, TimeUnit.SECONDS))
            assertEquals(1, calls.get())
        } finally {
            release.countDown()
            workers.shutdownNow()
        }
        val failed = runCatching { cache.render(owner, "other", policy, false) { error("temporary") } }
        assertTrue(failed.exceptionOrNull() is IllegalStateException)
        assertEquals("retry", cache.render(owner, "other", policy, false) { "retry" })
    }

    @Test fun preparationUsesExactReaderSourceAndAuthoredPolicy() {
        val html = "<p>Body<script>alert(1)</script></p>"
        val head = object : HtmlHeadPrefixProvider {
            override val headHtml = "<style>.message {}</style>"
            override val headPrefixHtml = "<style>.generatedonly {}</style>"
        }
        val processor = HtmlProcessor(setOf("reader"), head)
        val cache = ReaderHtmlCache()
        val owner = checkNotNull(cache.message("A", 1, 1, "m"))
        processor.prepareReaderHtml(html, owner) { true }

        val expected = processor.processForDisplay(html)
        val display = policy.copy(head = head.headHtml, generatedPrefix = head.headPrefixHtml)
        val prepared = cache.render(owner, html, display, false) {
            error("Expected the exact authored reader to be prepared")
        }
        assertEquals(expected, prepared)
        assertFalse(prepared.contains("generatedonly"))
        assertFalse(prepared.contains("<script"))
        assertEquals("fresh source", cache.render(owner, "$html<p>New</p>", display, false) { "fresh source" })
        assertTrue(processor.processForDisplay(html, true, owner).contains("generatedonly"))
    }

    @Test fun preparationDeclinesStaleForeignCanceledOversizedAndMismatchedRequests() {
        val cache = ReaderHtmlCache(maxEntries = 1, maxBytes = 1400)
        val previous = checkNotNull(cache.message("A", 1, 1, "m"))
        cache.removeAccount("A")
        val owner = checkNotNull(cache.message("A", 1, 1, "m"))
        val foreign = checkNotNull(ReaderHtmlCache().message("A", 1, 1, "m"))
        val authoritative = cache.render(owner, "body", policy, false) { "cached body" }
        val mismatch = policy.copy(head = "<style>.different {}</style>")
        val oversizedPolicy = policy.copy(head = "a".repeat(400))

        assertFalse(cache.prepare(previous, "old owner", policy, { true }) { error("stale") })
        assertFalse(cache.prepare(foreign, "foreign owner", policy, { true }) { error("foreign") })
        assertFalse(cache.prepare(owner, "new", policy, { false }) { error("canceled") })
        assertFalse(cache.prepare(owner, "a".repeat(ReaderHtmlCache.MAX_INPUT_CHARS + 1), policy, { true }) { error("large input") })
        assertFalse(cache.prepare(owner, "new", oversizedPolicy, { true }) { error("large policy") })
        assertFalse(cache.prepare(owner, "new", mismatch, { true }) { error("policy changed") })
        assertTrue(cache.prepare(owner, "body", policy, { true }) { error("already prepared") })
        assertFalse(cache.prepare(owner, "large result", policy, { true }) { "a".repeat(1000) })

        assertSame(authoritative, cache.render(owner, "body", policy, false) { error("evicted authoritative document") })
        assertEquals("ordinary result", cache.render(owner, "large result", policy, false) { "ordinary result" })
    }

    @Test fun canceledOrRetiredPreparationCannotPublish() {
        val cache = ReaderHtmlCache()
        val owner = checkNotNull(cache.message("A", 1, 1, "m"))
        val eligible = AtomicBoolean(true)
        cache.prepare(owner, "canceled", policy, eligible::get) {
            eligible.set(false)
            "obsolete canceled result"
        }
        assertEquals("fresh result", cache.render(owner, "canceled", policy, false) { "fresh result" })

        cache.prepare(owner, "retired", policy, { true }) {
            cache.removeAccount("A")
            "obsolete retired result"
        }
        val replacement = checkNotNull(cache.message("A", 1, 1, "m"))
        assertEquals("replacement", cache.render(replacement, "retired", policy, false) { "replacement" })

        val newerPolicy = policy.copy(head = "<style>.newer {}</style>")
        cache.prepare(replacement, "policy changed", policy, { true }) {
            cache.render(replacement, "newer document", newerPolicy, false) { "newer cached result" }
            "obsolete policy result"
        }
        assertEquals("newer cached result", cache.render(replacement, "newer document", newerPolicy, false) {
            error("evicted newer policy")
        })
        assertEquals("newer render", cache.render(replacement, "policy changed", newerPolicy, false) { "newer render" })
    }

    @Test fun firstSelectionKeepsCompatibleNeighborPreparationWhenCapacityAllows() {
        val cache = ReaderHtmlCache(maxEntries = 2)
        val neighbor = checkNotNull(cache.message("A", 1, 1, "neighbor"))
        val selected = checkNotNull(cache.message("A", 1, 2, "selected"))

        val prepared = cache.prepare(neighbor, "body", policy, { true }) {
            // Interleave the first authoritative render before the neighbor publishes.
            assertEquals("selected", cache.render(selected, "body", policy, false) { "selected" })
            "prepared"
        }

        assertTrue(prepared)
        assertEquals("prepared", cache.render(neighbor, "body", policy, false) { error("lost neighbor") })
    }

    @Test fun firstSelectionTakesPriorityOverNeighborAtCapacity() {
        val cache = ReaderHtmlCache(maxEntries = 1)
        val neighbor = checkNotNull(cache.message("A", 1, 1, "neighbor"))
        val selected = checkNotNull(cache.message("A", 1, 2, "selected"))

        val prepared = cache.prepare(neighbor, "body", policy, { true }) {
            cache.render(selected, "body", policy, false) { "selected" }
            "neighbor"
        }

        assertFalse(prepared)
        assertEquals("selected", cache.render(selected, "body", policy, false) { error("lost selection") })
    }

    @Test fun selectedReaderCanShareColdPreparationAfterItsSpeculativeLeaseIsCanceled() {
        val cache = ReaderHtmlCache(maxEntries = 1)
        val owner = checkNotNull(cache.message("A", 1, 1, "m"))
        val worker = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val eligible = AtomicBoolean(true)
        val speculative = worker.submit {
            cache.prepare(owner, "body", policy, eligible::get) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                "shared result"
            }
        }
        val selected = FutureTask {
            cache.render(owner, "body", policy, false) { error("Selected reader should share the exact preparation") }
        }
        val selectedThread = Thread(selected)
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            cache.prepare(owner, "body", policy, { true }) { error("duplicate preparation") }
            cache.prepare(owner, "other", policy, { true }) { error("exceeded preparation capacity") }

            selectedThread.start()
            awaitSharedTask(selectedThread, selected)
            eligible.set(false)
            release.countDown()
            speculative.get(5, TimeUnit.SECONDS)
            assertEquals("shared result", selected.get(5, TimeUnit.SECONDS))
            assertEquals("shared result", cache.render(owner, "body", policy, false) { error("lost selected result") })
        } finally {
            release.countDown()
            worker.shutdownNow()
            selectedThread.join(5000)
        }
    }

    @Test fun canceledPreparationReleasesSlotAfterSelectedWaiterIsInterrupted() {
        val cache = ReaderHtmlCache(maxEntries = 1)
        val owner = checkNotNull(cache.message("A", 1, 1, "m"))
        val worker = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val eligible = AtomicBoolean(true)
        val speculative = worker.submit {
            cache.prepare(owner, "body", policy, eligible::get) {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                "obsolete result"
            }
        }
        val selected = FutureTask {
            cache.render(owner, "body", policy, false) { error("Expected to join the shared task") }
        }
        val selectedThread = Thread(selected)
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            selectedThread.start()
            awaitSharedTask(selectedThread, selected)
            selectedThread.interrupt()
            val interruption = runCatching { selected.get(5, TimeUnit.SECONDS) }.exceptionOrNull()
            assertTrue(interruption?.cause is InterruptedException)
            eligible.set(false)
            release.countDown()
            speculative.get(5, TimeUnit.SECONDS)
            cache.prepare(owner, "another", policy, { true }) { "prepared again" }
            assertEquals("prepared again", cache.render(owner, "another", policy, false) { error("preparation slot leaked") })
            assertEquals("ordinary fresh result", cache.render(owner, "body", policy, false) { "ordinary fresh result" })
        } finally {
            release.countDown()
            worker.shutdownNow()
            selectedThread.join(5000)
        }
    }

    @Test fun failedPreparationReleasesSlotForAnotherAttempt() {
        val cache = ReaderHtmlCache(maxEntries = 1)
        val owner = checkNotNull(cache.message("A", 1, 1, "m"))
        val failure = runCatching {
            cache.prepare(owner, "body", policy, { true }) { error("temporary") }
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        cache.prepare(owner, "body", policy, { true }) { "retried" }
        assertEquals("retried", cache.render(owner, "body", policy, false) { error("failed preparation leaked") })
    }

    private fun awaitSharedTask(thread: Thread, selected: FutureTask<String>) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (thread.state != Thread.State.WAITING && !selected.isDone && System.nanoTime() < deadline) {
            Thread.yield()
        }
        assertEquals(Thread.State.WAITING, thread.state)
    }

    @Test fun readerUsesSameSanitizerAndKeepsGeneratedPrefixSeparate() {
        val html = "<html><body><p>Body</p></body></html>"
        val head = object : HtmlHeadPrefixProvider {
            override val headHtml = "<style>.message {}</style>"
            override val headPrefixHtml = "<style>.generatedonly {}</style>"
        }
        val processor = HtmlProcessor(setOf("reader"), head)
        val owner = checkNotNull(ReaderHtmlCache().message("A", 1, 1, "m"))
        val authored = processor.processForDisplay(html, false, owner)
        assertEquals(processor.processForDisplay(html), authored)
        assertSame(authored, processor.processForDisplay(html, false, owner))
        assertFalse(authored.contains("generatedonly"))
        val generated = processor.processForDisplay(html, true, owner)
        assertEquals(processor.processGeneratedContentForDisplay(html), generated)
        assertTrue(generated.contains("generatedonly"))
    }
}
