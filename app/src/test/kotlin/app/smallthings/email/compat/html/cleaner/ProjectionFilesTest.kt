package app.smallthings.email.compat.html.cleaner

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectionFilesTest {
    @get:Rule val temp = TemporaryFolder()
    private val owner = ReaderHtmlCache.ProjectionOwner(7, "synthetic", 1, 2, "42", 11, 100, true)
    private val style = ReaderHtmlCache.ProjectionStyle(true, false, 1, 2, 3, 4, "quote", "canvas")
    private val result = ReaderHtmlCache.ProjectionResult("<p>再見 🌊</p>", true)
    private fun key(id: Long = 2, source: String = "synthetic") =
        ProjectionRecord.address(owner.copy(id = id), style, source, 1)
    private fun open(dir: File = temp.root, bytes: Long = 8192) = ProjectionFiles(dir, bytes, 4096) {}
    private fun ProjectionFiles.put(address: ProjectionRecord.Address, ahead: Boolean = false, valid: () -> Boolean = { true }): Boolean =
        write(epoch, address, checkNotNull(ProjectionRecord.encode(address, result)), ahead, valid)

    @Test fun exactChecksSurviveRestartAndCorruptRecordsMiss() {
        val store = open()
        val address = key()
        assertThat(store.put(address)).isTrue()
        val reopened = open()
        assertThat(reopened.read(reopened.epoch, address)).isEqualTo(result)
        assertThat(reopened.read(reopened.epoch, key(source = "replacement"))).isNull()
        assertThat(reopened.read(reopened.epoch, ProjectionRecord.address(owner.copy(account = "another"), style, "synthetic", 1))).isNull()
        assertThat(reopened.read(reopened.epoch, ProjectionRecord.address(owner, style.copy(original = true), "synthetic", 1))).isNull()
        assertThat(reopened.read(reopened.epoch, ProjectionRecord.address(owner, style, "synthetic", 2))).isNull()
        val data = File(temp.root, address.fileName)
        val bytes = data.readBytes()
        bytes[bytes.size - 5] = (bytes[bytes.size - 5].toInt() xor 1).toByte()
        data.writeBytes(bytes)
        assertThat(reopened.read(reopened.epoch, address)).isNull()
        assertThat(ProjectionRecord.encode(address, result.copy(html = "\uD800"))).isNull()
    }

    @Test fun canonicalMemberChecksExactSourcePolicyAndRoot() {
        val store = open()
        val selected = checkNotNull(ReaderHtmlCache.shared.message("synthetic", 1, 2, "42"))
        val policy = HtmlDisplayPolicy("head", null, listOf("reader", "dark"))
        fun canonical(raw: String = "source", display: HtmlDisplayPolicy = policy, root: Long = 11, version: Long = 9) =
            ProjectionRecord.canonicalAddress(selected, root, display, selected.cache.contentDigest(raw), version)
        val html = ReaderHtmlCache.ProjectionResult("<p>verified résumé</p>", false)
        val projected = checkNotNull(ProjectionRecord.encode(key(), result))
        val sanitized = checkNotNull(ProjectionRecord.encode(canonical(), html))
        val combined = ProjectionRecord.combine(projected, sanitized)
        assertThat(store.write(store.epoch, key(), combined, ahead = true) { true }).isTrue()
        val reopened = open()
        assertThat(reopened.read(reopened.epoch, key())).isEqualTo(result)
        assertThat(reopened.read(reopened.epoch, canonical(), canonical = true)).isEqualTo(html)
        for (mismatch in listOf(canonical(raw = "Source"), canonical(root = 12), canonical(version = 10),
                canonical(display = policy.copy(generatedPrefix = "")), canonical(display = policy.copy(head = "HEAD")),
                canonical(display = policy.copy(classes = policy.classes.reversed())))) {
            assertThat(reopened.read(reopened.epoch, mismatch, canonical = true)).isNull()
        }
        combined[combined.lastIndex - 4] = (combined[combined.lastIndex - 4].toInt() xor 1).toByte()
        File(temp.root, key().fileName + ".ahead").writeBytes(combined)
        assertThat(reopened.read(reopened.epoch, canonical(), canonical = true)).isNull()
        assertThat(reopened.read(reopened.epoch, key())).isEqualTo(result)
        File(temp.root, key().fileName + ".ahead").writeBytes(projected)
        assertThat(reopened.read(reopened.epoch, canonical(), canonical = true)).isNull()
        assertThat(reopened.read(reopened.epoch, key())).isEqualTo(result)
    }

    @Test fun onlyDisplacedAheadRowsAreRetiredAndZeroFencesQueuedWrites() {
        val store = open(bytes = 12288)
        assertThat(store.put(key(1))).isTrue()
        assertThat(store.put(key(2), ahead = true)).isTrue()
        assertThat(store.put(key(3), ahead = true)).isTrue()
        store.retainAhead(ProjectionRecord.folderPrefix("synthetic", 1), setOf(key(3).fileName))
        assertThat(store.read(store.epoch, key(1))).isEqualTo(result)
        assertThat(store.read(store.epoch, key(2))).isNull()
        assertThat(store.read(store.epoch, key(3))).isEqualTo(result)
        val old = store.epoch
        store.trim(0)
        assertThat(store.bytes()).isEqualTo(0L)
        store.trim(4096)
        assertThat(store.write(old, key(), checkNotNull(ProjectionRecord.encode(key(), result))) { true }).isFalse()
        assertThat(store.put(key())).isTrue()
        assertThat(store.put(key(5), ahead = true)).isTrue()
        assertThat(store.page(null, 10).size).isEqualTo(1)
    }

    @Test fun storageReflectsSystemEvictionAndNeverListsUnexpectedNames() {
        val store = open()
        assertThat(store.put(key())).isTrue()
        File(temp.root, "private-looking-name").writeText("discard")
        assertThat(store.page(null, 5).map { it.id }).isEqualTo(listOf(key().fileName))
        assertThat(File(temp.root, key().fileName).delete()).isTrue()
        assertThat(store.page(null, 5).isEmpty()).isTrue()
        assertThat(store.bytes()).isEqualTo(0L)
    }

    @Test fun storageRemovalRejectsAReplacedRecordAndOnlyUnlinksTheReviewedFile() {
        val store = open(bytes = 12288)
        val address = key(1)
        val other = key(2)
        assertThat(store.put(address)).isTrue()
        assertThat(store.put(other)).isTrue()
        val file = File(temp.root, address.fileName)
        val selected = checkNotNull(store.page(null, 10).single { it.id == address.fileName }.removalHandle)
        val replacement = temp.newFile("replacement")
        replacement.writeBytes(file.readBytes())
        java.nio.file.Files.move(replacement.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        assertThat(store.removeEntry(selected)).isFalse()
        val current = checkNotNull(store.page(null, 10).single { it.id == address.fileName }.removalHandle)
        assertThat(store.removeEntry(current)).isTrue()
        assertThat(file.exists()).isFalse()
        assertThat(store.read(store.epoch, other)).isEqualTo(result)
    }

    @Test fun persistedNamesRemainCompatibleAcrossIdentityBufferSizes() {
        val longIdentifier = "a🌊\uD800".repeat(1500)
        val names = listOf(
            ProjectionRecord.fileName("", 0, 0, ""),
            ProjectionRecord.fileName("145", -1, 42, "00042"),
            ProjectionRecord.fileName(longIdentifier, Long.MAX_VALUE, Long.MIN_VALUE, longIdentifier),
        )
        // Golden digest of the three complete names produced by the original 8192-byte buffer implementation.
        val signature = java.security.MessageDigest.getInstance("SHA-256").digest(names.joinToString("\n").toByteArray())
        assertThat(signature.toHexString()).isEqualTo("48fa4e586458415485387bc70417da14ed4b2dc90ff2cbfbb41aeb121d8cfabc")
    }
}

class ReaderClassPaperTest {
    private val provider = object : HtmlHeadPrefixProvider {
        override val headHtml = ""
        override val headPrefixHtml = "<!-- reader -->"
    }
    private val processor = HtmlProcessor(emptySet(), provider)
    private val first = ".note {color:#222;background:#fff}"
    private val second = ".bottom {background-color:white;color:#555;padding:12px}"
    private val media = "@media (prefers-color-scheme: dark) { .note {background-color:#202124;color:#eee} }"
    private val meta = "<meta name='color-scheme' content='light dark'>"
    private val img = "<img src='cid:swatch@example.invalid' width='32' height='16' alt='Logo'>"
    private val table = "<table width='100%' cellpadding='0' cellspacing='0'><tr><td class='note'><p>Heading</p></td></tr>" +
        "<tr><td class='bottom'>$img Footer details</td></tr></table>"
    private val selector = "[data-email-reader-neutral]"

    private fun source(css: String, body: String = table, scheme: String = meta) =
        "<!doctype html><html><head>$scheme<style>$css</style></head><body>$body</body></html>"

    private fun clean(source: String) = Jsoup.parse(processor.processForDisplay(source))

    @Test
    fun respectsAuthorCascadeLayoutAndImageBacking() {
        for (suffix in listOf("", media)) {
            val original = source(first + second + suffix)
            val result = clean(original)
            val cells = result.select("td")
            assertEquals(if (suffix.isEmpty()) "paper" else "", cells[0].attr("data-email-reader-neutral"))
            assertEquals("paper", cells[1].attr("data-email-reader-neutral"))
            assertEquals("white-matte", result.selectFirst("img")!!.attr("data-email-reader-neutral"))
            assertEquals(first + second + suffix, result.selectFirst("style")!!.data())
            assertEquals("cid:swatch@example.invalid", result.selectFirst("img")!!.attr("src"))
            assertFalse(result.body().hasAttr("style"))
            assertEquals(
                listOf(cells[0].selectFirst("p")),
                result.select("[data-email-reader-prose]"),
            )
        }
    }

    @Test
    fun insetsOnlyTheUnpaddedParagraphOfAFullWidthNewsletter() {
        for (direction in listOf("ltr", "rtl")) {
            val original = source(first + second, scheme = "").replace("<body>", "<body dir='$direction'>")
            val result = clean(original)
            val paragraph = result.selectFirst("td.note > p")!!
            assertEquals(listOf(paragraph), result.select("[data-email-reader-prose]"))
            assertEquals("Heading", paragraph.text())
            assertEquals(direction, result.body().attr("dir"))
            assertEquals("100%", result.selectFirst("table")!!.attr("width"))
            assertEquals(first + second, result.selectFirst("style")!!.data())
            assertEquals("cid:swatch@example.invalid", result.selectFirst("td.bottom img")!!.attr("src"))
            assertTrue(result.select(selector).isEmpty())
            val ordinary = Jsoup.parse(HtmlProcessor(emptySet(), object : HtmlHeadProvider {
                override val headHtml = ""
            }).processForDisplay(original))
            assertTrue(ordinary.select("[data-email-reader-prose]").isEmpty())
        }
    }

    @Test
    fun paintOnlyDarkOverrideKeepsSenderColorsAndOneLogicalGutter() {
        val sheets = first + second + media
        for (scheme in listOf("", meta)) {
            val result = clean(source(sheets, scheme = scheme).replace("<body>", "<body dir='rtl'>"))
            val note = result.selectFirst("td.note")!!
            assertEquals(listOf(note.selectFirst("p")), result.select("[data-email-reader-prose]"))
            assertFalse(note.hasAttr("data-email-reader-neutral"))
            assertEquals(sheets, result.selectFirst("style")!!.data())
            assertEquals("cid:swatch@example.invalid", result.selectFirst("td.bottom img")!!.attr("src"))
            assertEquals(if (scheme.isEmpty()) "" else "white-matte",
                result.selectFirst("td.bottom img")!!.attr("data-email-reader-neutral"))
        }
    }

    @Test
    fun explicitZeroHorizontalPaddingStillGetsOneLogicalGutter() {
        fun checkGutter(css: String, headingHasDarkOverride: Boolean) {
            val result = clean(source(css).replace("<body>", "<body dir='rtl'>"))
            val note = result.selectFirst("td.note")!!
            val swatch = result.selectFirst("td.bottom img")!!
            assertEquals(css, listOf(note.selectFirst("p")), result.select("[data-email-reader-prose]"))
            assertEquals(if (headingHasDarkOverride) "" else "paper", note.attr("data-email-reader-neutral"))
            assertEquals(css, result.selectFirst("style")!!.data())
            assertEquals("cid:swatch@example.invalid", swatch.attr("src"))
            assertEquals("white-matte", swatch.attr("data-email-reader-neutral"))
        }

        for (padding in listOf("0", "0px", "8px 0", "8px 0 6px", "8px 00px 6px 0px")) {
            val reset = first.replace("color:#222", "padding:$padding;color:#222")
            checkGutter(reset + second, headingHasDarkOverride = false)
            val darkReset = media.replace("color:#eee", "color:#eee;padding:$padding")
            checkGutter(reset + second + darkReset, headingHasDarkOverride = true)
        }
    }

    @Test
    fun keepsAuthorSpacingMixedArtworkAndAmbiguousTableGrids() {
        fun unchanged(body: String = table, css: String = first + second) {
            assertTrue(body, clean(source(css, body, scheme = "")).select("[data-email-reader-prose]").isEmpty())
        }
        unchanged(css = first.replace("color:#222", "padding:0 12px;color:#222") + second)
        unchanged(css = first.replace("color:#222", "padding:8px 0 6px 2px;color:#222") + second)
        unchanged(css = first.replace("color:#222", "padding:2px;padding:0;color:#222") + second)
        unchanged(css = first + second + media.replace("color:#eee", "color:#eee;padding:0 9px"))
        unchanged(css = first + second + media.replace(".note {", ".note {padding:9px} .note {"))
        unchanged(css = first.replace("color:#222", "padding:12px;color:#222") + second + media)
        unchanged(css = first + second + "@media (max-width:320px){.note{color:#eee}}")
        unchanged(table.replace("Heading", "$img Heading"), first + second + media)
        unchanged(table.replace("cellpadding='0'", "cellpadding='12'"))
        unchanged(table.replace("width='100%'", "width='300'"))
        unchanged(table.replace("<p>Heading", "<p style='margin-inline:8px'>Heading"))
        unchanged(table.replace("<p>Heading", "Lead <p>Heading"))
        unchanged(table.replace("Heading</p>", "Heading $img</p>"))
        unchanged(table.replace("<td class='bottom'>", "<td>Other</td><td class='bottom'>"))
        unchanged(table.replace("<td class='bottom'>", "<td rowspan='2' class='bottom'>"))
        unchanged(table.replace("<td class='note'>", "<td colspan='2' class='note'>"))
        unchanged(table.replace(img, img.replace("width='32'", "width='800'")))
        unchanged(table.replace(img, img.replace("width='32'", "")))
        unchanged(table.replace(img, "<table><tr><td>Nested artwork</td></tr></table>"))
        unchanged("<div style='padding:12px'>$table</div>")
    }

    @Test
    fun declinesUnprovenOrAuthoredPaintAndImageOnlyCells() {
        fun neither(source: String) = assertTrue(source, clean(source).select(selector).isEmpty())
        neither(source(first + second, scheme = ""))
        for (extra in listOf(".bottom:hover{color:red}", "strong{color:#f00}", "/* open", media.dropLast(1),
            ".note{color:#000}", "@media screen{.note{color:#222}}", ".x{background:url(art)}",
            ".x{position:absolute}", " ".repeat(2049))) {
            neither(source(first + second + extra))
        }
        val branded = source(first.replace("#fff", "#2476aa") + second, table.replace(" Footer details", ""))
        neither(branded)
        val wrapped = source(first + second, "<div style='background:#236'>$table</div>")
        neither(wrapped)
        val mixed = clean(source(first + second, table.replace(img, "<a href='https://example.invalid'>$img</a>")))
        assertFalse(mixed.select("td")[1].hasAttr("data-email-reader-neutral"))
        for (unsupported in listOf("$img$img", img.replace("cid:swatch@example.invalid", "cid:"),
            img.replace(" alt=", " style='background:black' alt="))) {
            assertFalse(clean(source(first + second, table.replace(img, unsupported))).select("td")[1]
                .hasAttr("data-email-reader-neutral"))
        }
        assertFalse(clean(source(first + second, table.replace("Footer details", "\u200b"))).select("td")[1]
            .hasAttr("data-email-reader-neutral"))
        val external = clean(source(first + second, table.replace("cid:swatch@example.invalid", "https://example.invalid/img")))
        assertFalse(external.select("td")[1].hasAttr("data-email-reader-neutral"))
    }
}

class ReaderFormattingRecoveryTest {
    @Test
    fun rejectedSelectorsPreserveTheSafelistedMessageAcrossTheNativeBridge() {
        val source = """<!DOCTYPE html PUBLIC "-//W3C//DTD HTML 4.01//EN" "http://www.w3.org/TR/html4/strict.dtd">
            <html lang="ar"><head><style>.card { color: navy }</style><script>unsafeHead()</script></head>
            <body dir="rtl" onclick="unsafe()"><p class="card">First marker</p><script>unsafeBody()</script>
            <img src="cid:swatch" alt="Swatch"><p>Final marker</p></body></html>"""
        // The Rust cleaner unit suite also injects partial edits and unrelated failures.
        val policy = HtmlDisplayPolicy("", "", emptyList())
        for (selector in listOf("_bad", "-invalid")) {
            val css = ".card { color: navy } $selector { padding: 2px }"
            val input = source.replace(".card { color: navy }", css)
            val sender = Jsoup.parse(input)
            val doctype = sender.documentType()!!.outerHtml()
            val cleaned = Jsoup.parse(HtmlSanitizer.display(input, false, policy))

            assertThat(cleaned.documentType()!!.outerHtml()).isEqualTo(doctype)
            assertThat(sender.documentType()!!.outerHtml()).isEqualTo(doctype)
            assertThat(cleaned.body().attr("dir")).isEqualTo("rtl")
            assertThat(cleaned.select("p").map { it.text() }).isEqualTo(listOf("First marker", "Final marker"))
            assertThat(cleaned.select("script, [onclick], [data-email-reader-prose]").size).isEqualTo(0)
            assertThat(cleaned.selectFirst("style")!!.data()).isEqualTo(css)
            assertThat(cleaned.selectFirst("img")!!.attr("src")).isEqualTo("cid:swatch")
        }
    }
}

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

class ReaderInlineCardTest {
    private val display = object : HtmlHeadPrefixProvider {
        override val headHtml = "<meta name='viewport' content='width=device-width'>"
        override val headPrefixHtml = "<!-- reader -->"
    }
    private val meta = "<meta name='color-scheme' content='light dark'>"
    private val border = ".sender-card { border: 1px solid #a8a8a8; }"
    private val responsive = "@media screen and (max-width:480px) { .sender-card p { margin-block:10px } }"
    private val labelColor = "@media (prefers-color-scheme:dark) { .sender-label { color:#9977dd; } }"
    private val cardPaint = "background-color:#ffffff;color:#222222;padding:6px 18px 8px 11px"
    private val swatch = "cid:paired-swatch@example.invalid"
    private val label = "<div class='sender-label'>Delivery summary</div>"
    private val table = """
        <table width='90%' align='center' cellpadding='0' cellspacing='0'>
        <tr><td class='sender-card' style='$cardPaint'>
        <p>Your delivery is ready.</p><p>Open the details from the original notification.</p></td></tr>
        <tr><td align='center'><img src='$swatch' width='32' height='16' alt='Synthetic swatch'></td></tr>
        </table>
    """.trimIndent()
    private val paper = "data-email-reader-neutral"
    private val gutter = "data-email-reader-prose"

    private fun source(
        firstSheet: String = border + labelColor,
        secondSheet: String = responsive,
        message: String = label + table,
        scheme: String = meta,
        root: String = "<html>",
    ) = "<!doctype html>$root<head>$scheme<style>$firstSheet</style><style>$secondSheet</style></head>" +
        "<body>$message</body></html>"

    private fun clean(source: String, bodyClasses: Set<String> = setOf("app-root")): Document =
        Jsoup.parse(HtmlProcessor(bodyClasses, display).processForDisplay(source))

    @Test
    fun adaptOnlyTheTextCardAndInsetItsSeparateLabel() {
        val original = source().replace("<body>", "<body dir='rtl'>")
        val document = clean(original)
        val card = document.selectFirst("td.sender-card")!!
        val label = document.selectFirst(".sender-label")!!
        assertEquals(listOf(card), document.select("[$paper]"))
        assertEquals("paper", card.attr(paper))
        assertEquals(listOf(label), document.select("[$gutter]"))
        assertEquals("rtl", document.body().attr("dir"))
        assertEquals(cardPaint, card.attr("style"))
        assertEquals(listOf(border + labelColor, responsive), document.select("style").map { it.data() })
        assertEquals("90%", document.selectFirst("table")!!.attr("width"))
        assertEquals(swatch, document.selectFirst("img")!!.attr("src"))
    }

    @Test
    fun doNotTreatNonCssWhitespaceAsPartOfAnEligibleWhiteFill() {
        fun sample(separator: String): Document {
            val authoredStyle = cardPaint.replace(
                "background-color:#ffffff",
                "background-color:#851c42;background-color:${separator}#fff",
            )
            return clean(source(message = label + table.replace(cardPaint, authoredStyle)))
        }

        for (separator in listOf("&nbsp;", "&#x2003;", "&#xB;")) {
            val document = sample(separator)
            val card = document.selectFirst("td.sender-card")!!
            assertFalse(separator, card.hasAttr(paper))
            assertTrue(card.attr("style").startsWith("background-color:#851c42;"))
            assertEquals(listOf(document.selectFirst(".sender-label")), document.select("[${gutter}]"))
        }
        val tab = sample("&#x9;").selectFirst("td.sender-card")!!
        assertEquals("paper", tab.attr(paper))
        assertTrue(tab.attr("style").contains("background-color:\t#fff"))
    }

    @Test
    fun requiresTheStandardDoctypeForClassOwnership() {
        val relevantPaint = labelColor.replace(".sender-label", ".accent").replace("#9977dd", "#222")
        val caseVariants = label.replace("sender-label", "sender-label SENDER-CARD") +
            table.replace("<p>", "<p class='ACCENT'>")
        val html5 = source(firstSheet = border + labelColor + relevantPaint, message = caseVariants)
        val legacyDoctype = """<!DOCTYPE html PUBLIC "-//W3C//DTD HTML 4.01 Transitional//EN">"""
        val legacy = clean(html5.replace("<!doctype html>", legacyDoctype))
        assertTrue(legacy.select("[$paper], [$gutter]").isEmpty())
        assertEquals("-//W3C//DTD HTML 4.01 Transitional//EN", legacy.documentType()!!.publicId())
        assertEquals(listOf(border + labelColor + relevantPaint, responsive), legacy.select("style").map { it.data() })

        val standard = clean(html5)
        assertEquals(listOf(standard.selectFirst("td.sender-card")), standard.select("[$paper]"))
        assertEquals(listOf(standard.selectFirst(".sender-label")), standard.select("[$gutter]"))
    }

    @Test
    fun overlappingDarkPaintStaysWithItsAuthor() {
        val senderPaint = labelColor.replace(".sender-label", ".paint-owner")
            .replace("color:#9977dd", "background-color:#24364b !important; color:#f4f4f4 !important")
        val ancestorClass = table.replace("<table ", "<table class='paint-owner' ")
        val descendantClass = table.replace("<p>", "<p class='paint-owner'>")
        val cases = listOf(
            clean(source(firstSheet = border + senderPaint.replace(".paint-owner", ".sender-card"))),
            clean(source(firstSheet = border + senderPaint, message = label + ancestorClass)),
            clean(source(firstSheet = border + senderPaint, message = label + descendantClass)),
            clean(source(firstSheet = border + senderPaint, root = "<html class='paint-owner'>")),
            clean(source(firstSheet = border + senderPaint), bodyClasses = setOf("paint-owner")),
        )
        for (document in cases) {
            assertTrue(document.select("[$paper]").isEmpty())
            assertEquals(listOf(document.selectFirst(".sender-label")), document.select("[$gutter]"))
            assertTrue(document.selectFirst("style")!!.data().contains("#24364b !important"))
        }
    }

    @Test
    fun preserveAuthorLayoutAndUnknownStyles() {
        val paddedLabel = source(message = label.replace("<div ", "<div style='padding-inline:5px 11px' ") + table)
        val unknown = listOf(
            source(firstSheet = border + labelColor.replace(".sender-label", ".sender-label:hover")),
            source(firstSheet = border + labelColor.replace(".sender-label", ".sender-label, .sender-card")),
            source(firstSheet = border + labelColor.replace("#9977dd", "var(--sender-ink)")),
            source(firstSheet = border + labelColor + "@keyframes card { from { opacity:0 } }"),
            source(firstSheet = "@import 'author-layout.css';" + border + labelColor),
            source(firstSheet = border + labelColor, secondSheet = responsive.replace("margin-block", "margin-inline")),
            source(firstSheet = border + labelColor, secondSheet = responsive.replace("10px", "-10px")),
            source(firstSheet = border.replace("#a8a8a8", "currentColor") + labelColor),
            paddedLabel,
            source(message = label + table.replace("<p>", "<p style='writing-mode:vertical-rl'>")),
            source(root = "<html style='writing-mode:vertical-rl'>"),
        )
        for (original in unknown) {
            assertTrue(original, clean(original).select("[$paper], [$gutter]").isEmpty())
        }
        val padded = clean(paddedLabel).selectFirst(".sender-label")!!
        assertEquals("padding-inline:5px 11px", padded.attr("style"))
    }

    @Test
    fun preserveTheArtworkOnlyAndNoSchemeControls() {
        val artwork = table.replace(
            "<p>Your delivery is ready.</p><p>Open the details from the original notification.</p>",
            "<img src='$swatch' alt='Synthetic swatch'>",
        )
        val imageCard = clean(source(message = label + artwork))
        assertTrue(imageCard.select("[$paper]").isEmpty())
        assertEquals(2, imageCard.select("img[src='$swatch']").size)
        val none = clean(source(scheme = ""))
        assertFalse(none.selectFirst("td.sender-card")!!.hasAttr(paper))
        assertTrue(none.selectFirst(".sender-label")!!.hasAttr(gutter))
    }
}
