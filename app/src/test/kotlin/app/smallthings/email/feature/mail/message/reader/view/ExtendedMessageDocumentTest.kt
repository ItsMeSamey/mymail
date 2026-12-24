package app.smallthings.email.legacy.view

import android.app.Activity
import android.net.Uri
import android.util.Base64
import android.util.Base64InputStream
import android.webkit.WebResourceRequest
import app.smallthings.email.core.android.testing.RobolectricTest
import app.smallthings.email.core.android.webkit.WebViewConfig
import assertk.assertThat
import assertk.assertions.*
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.jsoup.Jsoup
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric

class ExtendedMessageDocumentTest : RobolectricTest() {
    private val remoteUrl = "https://image.example.invalid/logo.png"
    private val pngHeader = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10, 1, 2, 3)

    @Test
    fun stalledNavigationReportsOnceAndRetiredOrCommittedPagesStaySilent() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val doc = ExtendedMessageDocument.prepare("<p>Receipt</p>")
            val outcomes = mutableListOf<Throwable?>()
            fun page() = ExtendedMessageView(activity.get(), doc, WebViewConfig(false, true, 100),
                null, null, false, {}, {}) { outcomes += it }.also { it.loadDocument() }
            val stalled = page()
            page().retireDocument()
            val committed = page()
            committed.webViewClient.onPageCommitVisible(committed, doc.origin)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(11))
            stalled.webViewClient.onPageCommitVisible(stalled, doc.origin)
            assertThat(outcomes.size).isEqualTo(2)
            assertThat(outcomes.first()).isNull()
            assertThat(outcomes.last() is IOException).isTrue()
            stalled.retireDocument()
            committed.retireDocument()
        }
    }

    @Test
    fun originalShadowMarkupAndUnsupportedSourcesStayOutsideTheHandleMap() {
        val shadow = """<script>let s = "<img src='cid:script'>";</script><!--<img src="cid:comment">-->
            <img src="cid:one" SRC="cid:two"><img alt="<img src='cid:inner'>" src="cid:outer">
            <img src="./logo"><img src="intent://bad"><img src="file:///bad">"""
        val doc = ExtendedMessageDocument.prepare(shadow + """<img src="cid:a&amp;b" onerror="noop()">""")
        assertThat(doc.html).contains(shadow)
        val prefix = "cid:" + doc.origin.removePrefix("https://").removeSuffix(".invalid/") + "-"
        assertThat(doc.image(prefix + "0")).isEqualTo("cid:a&b")
        assertThat(doc.image(prefix + "1")).isNull()
        assertThat(doc.html).contains("src=\"${prefix}0\" onerror=\"noop()\"")
    }

    @Test
    fun projectionPreservesTheCompleteBodyAndScopedAttributes() {
        val text = "a".repeat(1_048_576)
        val source = """<!DOCTYPE html><html lang="ar"><head><style>td{padding:6px}</style></head><body>
            <p>FIRST$text</p><table><tr><td rowspan="2">الاثنين</td><td>09:30</td></tr><tr><td>12:20</td></tr></table>
            <img alt="local logo" src="cid:part01"><img alt="remote" src="$remoteUrl"><p>LAST</p></body></html>"""
        val document = ExtendedMessageDocument.prepare(source, "html { color: black }")
        val parsed = Jsoup.parse(document.html)
        assertThat(parsed.selectFirst("p")!!.text()).isEqualTo("FIRST$text")
        assertThat(parsed.select("p").last()!!.text()).isEqualTo("LAST")
        assertThat(parsed.selectFirst("td")!!.attr("rowspan")).isEqualTo("2")
        assertThat(parsed.selectFirst("td")!!.text()).isEqualTo("الاثنين")
        assertThat(parsed.head().child(0).attr("content")).contains("default-src 'none'")
        val scope = parsed.select("img").map { it.attr("src") }
        assertThat(document.image(scope[0])).isEqualTo("cid:part01")
        assertThat(document.image(scope[1])).isEqualTo(remoteUrl)
        val next = ExtendedMessageDocument.prepare(source)
        assertThat(next.image(scope[0])).isNull()
    }

    @Test
    fun extendedDeploymentDigestPreservesEveryDestinationAndBothImagePolicies() {
        val targets = (1..250).map { "https://example.invalid/build/check-$it" }
        val source = buildString {
            append("<html><head><style>td{padding:8px}.result{color:#268145}</style></head><body>")
            append("<table><tr><td><table>")
            targets.forEachIndexed { index, url ->
                append("<tr><td>Check ${index + 1}</td><td><a class='result' href='$url'>Passed</a></td></tr>")
            }
            append("</table></td></tr></table><img src='cid:inline-log'><img src='$remoteUrl'></body></html>")
        }
        val doc = ExtendedMessageDocument.prepare(source)
        val html = Jsoup.parse(doc.html)
        assertThat(html.select("tr").size).isEqualTo(251)
        assertThat(html.select("a").map { it.attr("href") }).isEqualTo(targets)
        assertThat(html.select("tr").last()!!.text()).isEqualTo("Check 250 Passed")
        assertThat(html.select("style").any { it.data().contains(".result{color:#268145}") }).isTrue()
        assertThat(html.select("img").map { doc.image(it.attr("src")) }).isEqualTo(listOf("cid:inline-log", remoteUrl))
        assertThat(html.head().child(0).attr("content")).contains("default-src 'none'")
    }

    @Test
    fun dominantUnclaimedWhiteTableUsesTheAuthorPaperDefaults() {
        val text = "Meeting schedule ".repeat(48)
        fun marked(style: String, other: String = "", css: String = "", attributes: String = ""): Boolean {
            val html = """<html><head><style>$css</style></head><body>
                <aside>$other</aside><table><tr><td><table style="$style" $attributes>
                <tr><td><span>$text</span><p>Last item</p></td></tr></table></td></tr></table></body></html>"""
            val doc = ExtendedMessageDocument.prepare(html)
            return Jsoup.parse(doc.html).selectFirst("html")!!.hasAttr("data-email-extended-paper")
        }
        assertThat(marked("background-color:#fff", "Short note", ".brand {color: #492275}")).isTrue()
        assertThat(marked("background-color:white", text)).isFalse()
        assertThat(marked("background-color:#eee")).isFalse()
        assertThat(marked("--label:'x;background-color:white;y'")).isFalse()
        assertThat(marked("background-color:white; background-attachment:fixed")).isFalse()
        assertThat(marked("background-color:white !important")).isFalse()
        assertThat(marked("background-color:white; background-image:url(cid:logo)")).isFalse()
        assertThat(marked("background-color:white", attributes = "data-email-reader-ink=black")).isFalse()
        assertThat(marked("background-color:white", css = "aside {background: #162031}")).isFalse()
        assertThat(marked("background-color:white", css = "table {background: #182035 !important}")).isFalse()
        assertThat(marked("background-color:white", css = "aside {background: #162031; color: currentColor}")).isFalse()
        assertThat(marked("background-color:white", css = ".night {background: #162031; color: #fff}")).isTrue()
        // A word inside sender content is not an independent foreground for this surface.
        assertThat(marked("background-color:white", css = ".night {background: #162031; --label:'x;color:red;y'}")).isFalse()
        assertThat(marked("background-color:white", css = ".night {background: #162031; --label:'x;color:red;y'; COLOR: #fff ! important}")).isTrue()
        assertThat(marked("background-color:white", css = ".night {background: #162031; color:red; color:inherit}")).isFalse()
        assertThat(marked("background-color:white", css = ".night {background: #162031; color:white; all:initial}")).isFalse()
    }

    @Test
    fun onlyAnExplicitlyBlockedRoundedRemoteAlternativeGetsTheReaderRule() {
        val gif = "data:image/gif;base64,R0lGODlhAQABAAAAACw="
        val source = """<!doctype html><html><head></head><body><p>First</p><table><tr><td rowspan="2">Rewards</td></tr></table>
            <a href="https://example.invalid/account"><img src="$remoteUrl" alt="Remote portrait" style="border-radius:50%;color:#663311"></a>
            <img alt="CID portrait" style="border-radius:50%" src="cid:part">
            <img alt="Data portrait" style="border-radius:50%" src="$gif">
            <img alt="Arrow" src="$remoteUrl"><img alt="" style="border-radius:50%" src="$remoteUrl"><p>Last</p></body></html>"""
        fun handles(doc: ExtendedMessageDocument) = Jsoup.parse(doc.html).select("img").map { it.attr("src") }
        val initial = ExtendedMessageDocument.prepare(source, blockedReader = true)
        val blocked = handles(initial)
        assertThat(initial.needsGrantedMarkup).isTrue()
        assertThat(blocked.map(initial::isBlockedAlternative)).isEqualTo(listOf(true, false, false, false, false))
        assertThat(blocked.map(initial::image)).isEqualTo(listOf(remoteUrl, "cid:part", gif, remoteUrl, remoteUrl))
        val granted = initial.forGrantedPictures()
        val permitted = handles(granted)
        assertThat(permitted.map(granted::isBlockedAlternative)).isEqualTo(List(5) { false })
        assertThat(permitted.map(granted::image)).isEqualTo(blocked.map(initial::image))
        assertThat(permitted.drop(1)).isEqualTo(blocked.drop(1))
        assertThat(granted.html).isEqualTo(initial.html.replace(blocked.first(), permitted.first()))
        assertThat(granted.needsGrantedMarkup).isFalse()
        assertThat(granted.forGrantedPictures()).isSameInstanceAs(granted)
        assertThat(initial.image(blocked.first() + "-forged")).isNull()
        val misleading = source.replace("border-radius:50%", "--sample:'x;border-radius:50%'")
        assertThat(ExtendedMessageDocument.prepare(misleading, blockedReader = true).needsGrantedMarkup).isFalse()
        assertThat(ExtendedMessageDocument.prepare(source).needsGrantedMarkup).isFalse()
        assertThat(ExtendedMessageDocument.prepare(source.replace("First", "x".repeat(384 * 1024)), blockedReader = true).needsGrantedMarkup).isFalse()
        val repeated = ExtendedMessageDocument.prepare("<html><head></head><body>" +
            """<img alt="Avatar" style="border-radius:50%" src="$remoteUrl">""".repeat(160) + "</body></html>", blockedReader = true)
        assertThat(handles(repeated).count(repeated::isBlockedAlternative)).isEqualTo(128)
        assertThat(handles(repeated).all { repeated.image(it) == remoteUrl }).isTrue()
    }

    @Test
    fun grantedReloadUsesAuthoredPicturesAndNeverOpensTheOldAlternativeHandle() {
        val source = """<html><head></head><body><img src="$remoteUrl" alt="Avatar" style="border-radius:50%"></body></html>"""
        val doc = ExtendedMessageDocument.prepare(source, blockedReader = true)
        val blocked = Jsoup.parse(doc.html).selectFirst("img")!!.attr("src")
        val remote = mock<ReaderImageResolver>()
        whenever(remote.openNativePicture(remoteUrl)).thenAnswer { pngHeader.inputStream() }
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            var ready = 0
            var lost = 0
            val view = ExtendedMessageView(owner.get(), doc, WebViewConfig(false, true, 170), null, remote, false, {}, {}) { ready++ }
            view.onLostAfterCommit = { lost++ }
            view.loadDocument()
            val client = view.webViewClient
            fun request(handle: String): java.io.InputStream? {
                val request = mock<WebResourceRequest>()
                whenever(request.url).thenReturn(Uri.parse(handle))
                whenever(request.method).thenReturn("GET")
                return client.shouldInterceptRequest(view, request)?.data
            }
            val first = org.robolectric.Shadows.shadowOf(view).lastLoadDataWithBaseURL
            client.onPageCommitVisible(view, first.baseUrl)
            assertThat(request(blocked)).isNull()
            verify(remote, never()).openNativePicture(remoteUrl)
            view.showRemotePictures()
            val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
            while (org.robolectric.Shadows.shadowOf(view).lastLoadDataWithBaseURL.baseUrl == first.baseUrl && System.nanoTime() < deadline) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(4)
            }
            val reload = org.robolectric.Shadows.shadowOf(view).lastLoadDataWithBaseURL
            assertThat(reload.baseUrl).isNotEqualTo(first.baseUrl)
            val permitted = Jsoup.parse(checkNotNull(reload.data)).selectFirst("img")!!.attr("src")
            assertThat(permitted).isNotEqualTo(blocked)
            assertThat(request(blocked)).isNull()
            verify(remote, never()).openNativePicture(remoteUrl)
            assertThat(checkNotNull(request(permitted)).use { it.read() }).isEqualTo(137)
            verify(remote).openNativePicture(remoteUrl)
            client.onPageCommitVisible(view, "data:text/html;charset=utf-8;base64,")
            val failure = mock<WebResourceRequest>()
            whenever(failure.url).thenReturn(Uri.parse(reload.baseUrl))
            whenever(failure.isForMainFrame).thenReturn(true)
            client.onReceivedError(view, failure, mock())
            assertThat(ready).isEqualTo(1)
            assertThat(lost).isEqualTo(0)
            view.retireDocument()
            assertThat(request(permitted)).isNull()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun permissionGrantedBeforeMountUsesTheFirstNavigationAndRetirementCancelsPendingMarkup() {
        val doc = ExtendedMessageDocument.prepare(
            """<html><head></head><body><img src="$remoteUrl" alt="A portrait" style="border-radius:50%"></body></html>""",
            blockedReader = true,
        )
        Robolectric.buildActivity(Activity::class.java).setup().use { owner ->
            var staleReady = 0
            val stale = ExtendedMessageView(owner.get(), doc, WebViewConfig(false, true, 100), null, null, true, {}, {}) { staleReady++ }
            val staleClient = stale.webViewClient
            val queuedMain = StandardTestDispatcher()
            Dispatchers.setMain(queuedMain)
            try {
                stale.loadDocument()
                assertThat(org.robolectric.Shadows.shadowOf(stale).lastLoadDataWithBaseURL).isNull()
                stale.retireDocument()
                queuedMain.scheduler.runCurrent()
                staleClient.onPageCommitVisible(stale, doc.origin)
            } finally {
                Dispatchers.resetMain()
            }
            var ready = 0
            val view = ExtendedMessageView(owner.get(), doc, WebViewConfig(false, true, 100), null, null, true, {}, {}) { ready++ }
            view.loadDocument()
            val shadow = org.robolectric.Shadows.shadowOf(view)
            val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5)
            while (shadow.lastLoadDataWithBaseURL == null && System.nanoTime() < deadline) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(4)
            }
            val first = checkNotNull(shadow.lastLoadDataWithBaseURL)
            assertThat(first.baseUrl).isEqualTo(doc.origin)
            val permitted = Jsoup.parse(checkNotNull(first.data)).selectFirst("img")!!.attr("src")
            assertThat(doc.image(permitted)).isEqualTo(remoteUrl)
            assertThat(doc.isBlockedAlternative(permitted)).isFalse()
            assertThat(org.robolectric.Shadows.shadowOf(stale).lastLoadDataWithBaseURL).isNull()
            assertThat(staleReady).isEqualTo(0)
            view.webViewClient.onPageCommitVisible(view, first.baseUrl)
            assertThat(ready).isEqualTo(1)
            view.retireDocument()
        }
    }

    @Test
    fun webViewLoadsItsPreparedMainDocumentAndReportsLocalLoadFailure() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val document = ExtendedMessageDocument.prepare(
                "<table><tr><td rowspan='2'>Release is live</td></tr><tr><td>Preview</td></tr></table>",
            )
            var failure: Throwable? = null
            val view = ExtendedMessageView(activity.get(), document, WebViewConfig(false, true, 100),
                null, null, false, {}, {}) { failure = it }
            val internalUrl = "data:text/html;charset=utf-8;base64,"
            fun mainRequest(url: String): WebResourceRequest {
                val request = mock<WebResourceRequest>()
                whenever(request.url).thenReturn(Uri.parse(url))
                whenever(request.method).thenReturn("GET")
                whenever(request.isForMainFrame).thenReturn(true)
                return request
            }
            view.loadDocument()
            val navigation = org.robolectric.Shadows.shadowOf(view).lastLoadDataWithBaseURL
            assertThat(navigation.baseUrl).isEqualTo(document.origin)
            assertThat(navigation.data).isEqualTo(document.html)
            val client = view.webViewClient
            assertThat(client.shouldInterceptRequest(view, mainRequest(internalUrl))).isNull()
            assertThat(client.shouldInterceptRequest(view, mainRequest(document.origin))).isNull()
            assertThat(client.shouldInterceptRequest(view, mainRequest("https://other.invalid/"))).isNotNull()
            client.onReceivedError(view, mainRequest(internalUrl), mock())
            assertThat(failure).isNotNull().isInstanceOf<java.io.IOException>()
            view.retireDocument()
            assertThat(client.shouldInterceptRequest(view, mainRequest(internalUrl))).isNotNull()
        }
    }

    @Test
    fun onlyTheCurrentDeclaredImageAfterConsentCanReadBytes() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val document = ExtendedMessageDocument.prepare("<img src='$remoteUrl'>")
            val handle = Jsoup.parse(document.html).selectFirst("img")!!.attr("src")
            val remote = mock<ReaderImageResolver>()
            whenever(remote.openNativePicture(remoteUrl)).thenAnswer { pngHeader.inputStream() }
            var ready = 0
            val view = ExtendedMessageView(activity.get(), document, WebViewConfig(false, false, 125),
                null, remote, false, {}, {}) { error ->
                assertThat(error).isNull()
                ready++
            }
            val client = view.webViewClient
            fun request(url: String): java.io.InputStream? {
                val request = mock<WebResourceRequest>()
                whenever(request.url).thenReturn(Uri.parse(url))
                whenever(request.method).thenReturn("GET")
                return client.shouldInterceptRequest(view, request)?.data
            }
            assertThat(view.settings.blockNetworkLoads).isTrue()
            assertThat(view.settings.javaScriptEnabled).isFalse()
            assertThat(view.settings.allowFileAccess).isFalse()
            assertThat(view.settings.allowContentAccess).isFalse()
            assertThat(request(handle)).isNull()
            verify(remote, never()).openNativePicture(remoteUrl)
            view.showRemotePictures()
            assertThat(request(remoteUrl)).isNull()
            assertThat(request("file:///android_asset/unused")).isNull()
            assertThat(request("content://unowned/unused")).isNull()
            val stream = checkNotNull(request(handle))
            assertThat(stream.read()).isEqualTo(137)
            client.onPageCommitVisible(view, "https://other.invalid/")
            assertThat(ready).isZero()
            client.onPageCommitVisible(view, document.origin)
            client.onPageCommitVisible(view, document.origin)
            assertThat(ready).isEqualTo(1)
            view.retireDocument()
            assertThat(stream.read()).isEqualTo(-1)
            assertThat(request(handle)).isNull()
            verify(remote).openNativePicture(remoteUrl)
        }
    }

    @Test
    fun inlineDataImagesMatchTheAsciiDecoderThroughInterceptionAndRetirement() {
        val bytes = ByteArray(32 * 1024) { it.toByte() }.also { pngHeader.copyInto(it) }
        val plain = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val payloads = listOf(
            plain,
            // Place a supplementary character across the encoder's 8192-char input boundary.
            plain.take(8191) + "😀\uD800\u0100 \r\n" + plain.drop(8191),
            plain.take(8191) + "%20" + plain.drop(8191),
            plain.dropLast(1) + "=A",
        )
        val source = payloads.joinToString("") { "<img src='DATA:IMAGE/PNG;BASE64,$it'>" }
        val document = ExtendedMessageDocument.prepare(source)
        val handles = Jsoup.parse(document.html).select("img").map { it.attr("src") }
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val view = ExtendedMessageView(activity.get(), document, WebViewConfig(false, true, 100),
                null, null, false, {}, {}) {}
            fun open(handle: String): java.io.InputStream? {
                val request = mock<WebResourceRequest>()
                whenever(request.url).thenReturn(Uri.parse(handle))
                whenever(request.method).thenReturn("GET")
                return view.webViewClient.shouldInterceptRequest(view, request)?.data
            }
            fun decode(block: () -> ByteArray?): ByteArray? = try { block() } catch (_: IOException) { null }
            for ((index, handle) in handles.withIndex()) {
                val expected = decode {
                    Base64InputStream(payloads[index].byteInputStream(Charsets.US_ASCII), Base64.DEFAULT)
                        .use { it.readBytes() }
                }
                val actual = decode { open(handle)?.use { it.readBytes() } }
                assertThat(actual.contentEquals(expected)).isTrue()
                if (index < 2) assertThat(bytes.contentEquals(expected)).isTrue()
            }
            val partial = checkNotNull(open(handles.first()))
            partial.use {
                assertThat(it.read()).isEqualTo(137)
                view.retireDocument()
                assertThat(it.read()).isEqualTo(-1)
            }
        }
    }

    @Test
    fun consentReloadClosesThePreviousInlineStreamAndAllowsItsReplay() {
        val encoded = Base64.encodeToString(pngHeader, Base64.NO_WRAP)
        val doc = ExtendedMessageDocument.prepare("<img src='data:image/png;base64,$encoded'>")
        val handle = Jsoup.parse(doc.html).selectFirst("img")!!.attr("src")
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val view = ExtendedMessageView(activity.get(), doc, WebViewConfig(false, true, 100),
                null, null, false, {}, {}) {}
            val request = mock<WebResourceRequest>()
            whenever(request.url).thenReturn(Uri.parse(handle))
            whenever(request.method).thenReturn("GET")
            fun open() = checkNotNull(view.webViewClient.shouldInterceptRequest(view, request)?.data)
            val first = open()
            assertThat(first.read()).isEqualTo(137)
            view.showRemotePictures()
            assertThat(first.read()).isEqualTo(-1)
            assertThat(open().use { it.readBytes() }.contentEquals(pngHeader)).isTrue()
            view.retireDocument()
        }
    }

    @Test
    fun readLimitAndMagicCheckApplyToApprovedStreams() {
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val remote = mock<ReaderImageResolver>()
            val document = ExtendedMessageDocument.prepare("<img src='$remoteUrl'>")
            val handle = Jsoup.parse(document.html).selectFirst("img")!!.attr("src")
            val view = ExtendedMessageView(activity.get(), document, WebViewConfig(false, true, 100),
                null, remote, true, {}, {}) {}
            val req = mock<WebResourceRequest>()
            whenever(req.url).thenReturn(Uri.parse(handle))
            whenever(req.method).thenReturn("GET")
            whenever(remote.openNativePicture(remoteUrl)).thenReturn("<svg>not raster</svg>".byteInputStream())
            assertThat(view.webViewClient.shouldInterceptRequest(view, req)?.data).isNull()
            whenever(remote.openNativePicture(remoteUrl)).thenAnswer {
                val bytes = ByteArray(8 * 1024 * 1024 + 1)
                pngHeader.copyInto(bytes)
                bytes.inputStream()
            }
            fun totalRead(): Long {
                val stream = checkNotNull(view.webViewClient.shouldInterceptRequest(view, req)?.data)
                val buffer = ByteArray(8192)
                return stream.use {
                    var total = 0L
                    var count = it.read(buffer)
                    while (count > 0) {
                        total += count
                        count = it.read(buffer)
                    }
                    total
                }
            }
            assertThat(totalRead()).isEqualTo(8L * 1024 * 1024)
            assertThat(totalRead()).isEqualTo(8L * 1024 * 1024)
            assertThat(view.webViewClient.shouldInterceptRequest(view, req)?.data).isNull()
            // One rejected signature and two accepted responses. No new request once exhausted.
            verify(remote, times(3)).openNativePicture(remoteUrl)
            view.retireDocument()
        }
    }
}
