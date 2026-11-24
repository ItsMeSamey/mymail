package app.smallthings.email.compat.html.cleaner

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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
