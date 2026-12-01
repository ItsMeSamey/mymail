package app.smallthings.email.android

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.smallthingz.blitz.EmailHtmlView
import org.smallthingz.blitz.MessageBodyView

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
                assertTrue(text.contains("Invoice") && text.contains("42"))
                assertFalse(text.contains("Hidden content") || text.contains("Script contents"))
                assertTrue(reader.measuredHeight > 0)
                assertFalse(children.any { it is EditText || it is android.webkit.WebView })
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
        assertEquals(listOf("cid:invoice"), opened)
        opened.clear()
        MessageBodyView.prepareForPrint(context, html, 380, 800, recorder, recorder)
        assertEquals(listOf("cid:invoice", "https://example.invalid/logo"), opened)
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
                assertTrue(natural.getChildAt(0).width > 320)
                assertTrue(natural.canScrollHorizontally(1))
                val fitted = present(true)
                assertFalse(fitted is android.widget.HorizontalScrollView)
                assertTrue(fitted.descendants().all { it.width <= 320 })
                assertTrue(fitted.descendants().filterIsInstance<TextView>().any { it.text.contains("Wide invoice") })
            }
        }
        checkNotNull(result).getOrThrow()
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
        }
    }
}
