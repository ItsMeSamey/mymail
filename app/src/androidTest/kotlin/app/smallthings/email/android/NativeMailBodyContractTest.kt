package app.smallthings.email.android

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.pdf.PrintedPdfDocument
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.compat.html.cleaner.HtmlDisplayPolicy
import app.smallthings.email.compat.html.cleaner.HtmlSanitizer
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.legacy.view.ExtendedMessageDocument
import app.smallthings.email.legacy.view.ExtendedMessageView
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

internal fun <T> readerMain(action: () -> T): T {
    val task = FutureTask { action() }
    InstrumentationRegistry.getInstrumentation().runOnMainSync(task)
    return task.get()
}

@RunWith(AndroidJUnit4::class)
class NativeMailBodyContractTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private class Request(
        url: String,
        private val main: Boolean = false,
        private val gesture: Boolean = false,
        private val verb: String = "GET",
    ) : WebResourceRequest {
        private val uri = Uri.parse(url)
        override fun getUrl() = uri
        override fun isForMainFrame() = main
        override fun isRedirect() = false
        override fun hasGesture() = gesture
        override fun getMethod() = verb
        override fun getRequestHeaders() = mutableMapOf<String, String>()
    }

    private fun clean(html: String) = HtmlSanitizer.display(html, false, HtmlDisplayPolicy("", null, emptyList()))

    private fun browser(
        document: ExtendedMessageDocument,
        fit: Boolean = true,
        forPrint: Boolean = false,
        onLink: (String) -> Unit = {},
        ready: (Throwable?) -> Unit = {},
    ) = ExtendedMessageView(context, document, WebViewConfig(false, fit, 125),
        null, null, false, onLink, {}, forPrint = forPrint, onReady = ready)

    @Test fun sanitizedItineraryRetainsTableSemanticsWithoutActiveContent() {
        val source = clean("""<body dir="rtl"><table dir="ltr" style="width:760px">
            <tr><th scope="rowgroup" dir="rtl" rowspan="2">Tuesday</th><td>Morning</td></tr>
            <tr><td>Afternoon</td></tr><tr><td colspan="2">Invoice 42</td></tr></table>
            <form><input value="Enter details"></form><script>bad()</script></body>""")
        val document = ExtendedMessageDocument.prepare(source)
        val html = Jsoup.parse(document.html)
        assertTrue(html.select("form,input,script").isEmpty())
        assertTrue(html.head().select("meta").any { it.attr("content").contains("default-src 'none'") })
        assertEquals("ltr", html.select("table").single().attr("dir"))
        val header = html.select("th[rowspan=2]").single()
        assertEquals("rtl", header.attr("dir"))
        assertEquals("rowgroup", header.attr("scope"))
        assertEquals("Tuesday", header.text())
        assertEquals(listOf("Morning", "Afternoon", "Invoice 42"), html.select("td").eachText())
        assertEquals("2", html.select("td").last()!!.attr("colspan"))
        readerMain {
            for (fit in listOf(false, true)) {
                val view = browser(document, fit)
                try {
                    with(view.settings) {
                        assertEquals(fit, loadWithOverviewMode)
                        assertTrue(useWideViewPort)
                        assertEquals((125 * context.resources.configuration.fontScale).roundToInt(), textZoom)
                        assertFalse(javaScriptEnabled || allowFileAccess || allowContentAccess || domStorageEnabled)
                        assertTrue(blockNetworkLoads)
                        assertEquals(WebSettings.LOAD_NO_CACHE, cacheMode)
                    }
                } finally { view.retireDocument() }
            }
        }
    }

    @Test fun onlyUserActivatedMainFrameLinksReachTheReaderAndRetiredPagesStaySilent() {
        val target = "https://example.invalid/receipt"
        val doc = ExtendedMessageDocument.prepare(clean("""<a href="$target">Receipt</a>"""))
        val links = mutableListOf<String>()
        readerMain {
            val view = browser(doc, onLink = { links.add(it) })
            val client = view.webViewClient
            try {
                fun navigate(url: String, main: Boolean = true, gesture: Boolean = true) {
                    assertTrue(client.shouldOverrideUrlLoading(view, Request(url, main, gesture)))
                }
                navigate(target, main = false)
                navigate(target, gesture = false)
                navigate("file:///blocked")
                navigate("javascript:void(0)")
                navigate(target)
                navigate("mailto:reply@example.invalid")
            } finally { view.retireDocument() }
            assertTrue(client.shouldOverrideUrlLoading(view, Request(target, true, true)))
            assertEquals(listOf(target, "mailto:reply@example.invalid"), links)
        }
    }

    @Test fun readerAndPrintRestrictImagesToOwnedHandlesAndRecognizedRasterData() {
        val url = "https://example.invalid/pixel"
        val png = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
        val source = """<img src="$url" alt="Portrait"><img src="$png" alt="Local logo">
            <img src="data:image/png;base64,PHN2Zz48L3N2Zz4=" alt="Invalid raster">"""
        val doc = ExtendedMessageDocument.prepare(source, blockedReader = true)
        val images = Jsoup.parse(doc.html).select("img")
        val remote = images[0].attr("src")
        val inline = images[1].attr("src")
        val invalid = images[2].attr("src")
        assertEquals("Local logo", images[1].attr("alt"))
        assertEquals(url, doc.image(remote))
        assertEquals(png, doc.image(inline))
        assertNull(ExtendedMessageDocument.prepare(source).image(inline))
        for (printing in listOf(false, true)) {
            val view = readerMain { browser(doc, forPrint = printing) }
            val client = readerMain { view.webViewClient }
            try {
                fun response(request: Request) = checkNotNull(client.shouldInterceptRequest(view, request))
                assertNull(response(Request(url)).data)
                assertNull(response(Request(invalid)).data)
                assertNull(response(Request(remote)).data)
                assertNull(response(Request(inline, verb = "POST")).data)
                assertNull(response(Request(inline, main = true)).data)
                val image = response(Request(inline))
                assertEquals("image/png", image.mimeType)
                checkNotNull(image.data).use { assertEquals(137, it.read()) }
            } finally { readerMain { view.retireDocument() } }
            assertNull(checkNotNull(client.shouldInterceptRequest(view, Request(inline))).data)
        }
    }

    @Test fun androidPdfWriterProducesAReadablePageWithMessageText() {
        val attributes = PrintAttributes.Builder()
            .setMediaSize(PrintAttributes.MediaSize.ISO_A5)
            .setResolution(PrintAttributes.Resolution("pdf", "PDF", 300, 300))
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()
        val document = ExtendedMessageDocument.prepare(clean(
            "<table><tr><td rowspan='2'>Invoice</td><td>42</td></tr><tr><td>Paid</td></tr></table>",
        ))
        val loaded = CountDownLatch(1)
        var error: Throwable? = null
        val file = File.createTempFile("reader-print", ".pdf", context.cacheDir)
        val view = readerMain { browser(document, forPrint = true) { error = it; loaded.countDown() } }
        try {
            PrintedPdfDocument(context, attributes).use { pdf ->
                val bounds = pdf.pageContentRect
                readerMain {
                    view.measure(View.MeasureSpec.makeMeasureSpec(bounds.width(), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(bounds.height(), View.MeasureSpec.EXACTLY))
                    view.layout(0, 0, bounds.width(), bounds.height())
                    view.loadDocument()
                }
                assertTrue("Print document load timed out", loaded.await(15, TimeUnit.SECONDS))
                error?.let { throw it }
                val found = CountDownLatch(1)
                var occurrences = 0
                readerMain {
                    view.setFindListener { _, count, done ->
                        if (done) {
                            occurrences = count
                            found.countDown()
                        }
                    }
                    view.findAllAsync("Invoice")
                }
                assertTrue("WebView search timed out", found.await(10, TimeUnit.SECONDS))
                assertEquals("A spanning cell should render once", 1, occurrences)
                readerMain {
                    val page = pdf.startPage(0)
                    try {
                        page.canvas.drawColor(Color.WHITE)
                        view.draw(page.canvas)
                    } finally { pdf.finishPage(page) }
                }
                file.outputStream().use(pdf::writeTo)
            }
            PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
                assertEquals(1, renderer.pageCount)
                renderer.openPage(0).use { page ->
                    val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val pixels = IntArray(bitmap.width * bitmap.height)
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        assertTrue(pixels.count { Color.red(it) < 128 } > 20)
                        assertFalse("Plain mail text must not receive a block outline", pixels.indices.any {
                            it % bitmap.width > bitmap.width * 3 / 4 && Color.red(pixels[it]) < 128
                        })
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
        } finally {
            readerMain { view.retireDocument() }
            file.delete()
        }
    }
}
