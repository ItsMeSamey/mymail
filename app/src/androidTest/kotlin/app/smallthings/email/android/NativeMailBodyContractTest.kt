package app.smallthings.email.android

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.pdf.PrintedPdfDocument
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.smallthingz.blitz.EmailHtmlView
import org.smallthingz.blitz.MessageBodyView
import java.io.File

@RunWith(AndroidJUnit4::class)
class NativeMailBodyContractTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Test fun unsanitizedMailProducesNativeTextAndNoFormControls() {
        val html = """<style>.omit { display:none }</style><p>Invoice <b>42</b></p>
            <p class="omit">Hidden content</p><form><input value="Enter details"></form>
            <script type="text/plain">Script contents</script>"""
        val document = EmailHtmlView.prepare(context, html, 380, 800, false)
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync {
            result = runCatching {
                val reader = EmailHtmlView(context)
                reader.setDocument(document, emptyMap())
                reader.measure(View.MeasureSpec.makeMeasureSpec(380, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.UNSPECIFIED)
                reader.layout(0, 0, reader.measuredWidth, reader.measuredHeight)
                val children = reader.descendants().toList()
                val text = children.filterIsInstance<TextView>().joinToString(" ") { it.text }
                assertThat(text.contains("Invoice") && text.contains("42")).isTrue()
                assertThat(text.contains("Hidden content") || text.contains("Script contents")).isFalse()
                assertThat(reader.measuredHeight > 0).isTrue()
                assertThat(children.any { it is EditText || it is android.webkit.WebView }).isFalse()
            }
        }
        checkNotNull(result).getOrThrow()
    }

    @Test fun printingOnlyRequestsApprovedSourcesAndDeduplicatesThem() {
        val html = """<p>Receipt</p><img src="cid:invoice"><img src="https://example.invalid/logo">
            <img src="https://example.invalid/logo">"""
        val opened = mutableListOf<String>()
        val recorder = MessageBodyView.ImageProvider { url -> opened.add(url); null }
        MessageBodyView.prepareForPrint(context, html, 380, 800, recorder, null)
        assertThat(opened).isEqualTo(listOf("cid:invoice"))
        opened.clear()
        MessageBodyView.prepareForPrint(context, html, 380, 800, recorder, recorder)
        assertThat(opened).isEqualTo(listOf("cid:invoice", "https://example.invalid/logo"))
    }

    @Test fun wideNewsletterUsesTheReadersFitPreference() {
        val html = "<div style='width:760px'><p>Wide invoice</p></div>"
        val document = EmailHtmlView.prepare(context, html, 320, 480, false)
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync {
            result = runCatching {
                val reader = EmailHtmlView(context)
                fun present(fit: Boolean): View {
                    reader.setAutoFitWidth(fit)
                    reader.setDocument(document, emptyMap())
                    reader.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.UNSPECIFIED)
                    reader.layout(0, 0, reader.measuredWidth, reader.measuredHeight)
                    return reader.getChildAt(0)
                }
                val natural = present(false) as android.widget.HorizontalScrollView
                assertThat(natural.getChildAt(0).width > 320).isTrue()
                assertThat(natural.canScrollHorizontally(1)).isTrue()
                val fitted = present(true)
                assertThat(fitted is android.widget.HorizontalScrollView).isFalse()
                assertThat(fitted.descendants().all { it.width <= 320 }).isTrue()
                assertThat(fitted.descendants().filterIsInstance<TextView>().any { it.text.contains("Wide invoice") }).isTrue()
            }
        }
        checkNotNull(result).getOrThrow()
    }

    @Test fun androidPdfWriterProducesAReadablePageWithMessageText() {
        val attributes = PrintAttributes.Builder()
            .setMediaSize(PrintAttributes.MediaSize.ISO_A5)
            .setResolution(PrintAttributes.Resolution("pdf", "PDF", 300, 300))
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()
        val file = File.createTempFile("reader-print", ".pdf", context.cacheDir)
        try {
            val pdf = PrintedPdfDocument(context, attributes)
            try {
                val bounds = pdf.pageContentRect
                val document = MessageBodyView.prepareForPrint(context, "<p>Invoice 42</p>",
                    bounds.width(), bounds.height(), null, null)
                var result: Result<Unit>? = null
                instrumentation.runOnMainSync {
                    result = runCatching {
                        val view = EmailHtmlView(context)
                        document.applyTo(view)
                        view.measure(View.MeasureSpec.makeMeasureSpec(bounds.width(), View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.UNSPECIFIED)
                        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
                        val page = pdf.startPage(0)
                        try {
                            page.canvas.drawColor(Color.WHITE)
                            view.draw(page.canvas)
                        } finally {
                            pdf.finishPage(page)
                        }
                    }
                }
                checkNotNull(result).getOrThrow()
                file.outputStream().use(pdf::writeTo)
            } finally {
                pdf.close()
            }
            PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
                assertThat(renderer.pageCount).isEqualTo(1)
                renderer.openPage(0).use { page ->
                    val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val pixels = IntArray(bitmap.width * bitmap.height)
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        assertThat(pixels.count { Color.red(it) < 128 } > 20).isTrue()
                        assertThat(pixels.indices.any {
                            it % bitmap.width > bitmap.width * 3 / 4 && Color.red(pixels[it]) < 128
                        }, "Plain mail text must not receive a block outline").isFalse()
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
        } finally {
            file.delete()
        }
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
        }
    }
}
