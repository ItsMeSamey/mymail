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

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (i in 0 until childCount) yieldAll(getChildAt(i).descendants())
        }
    }
}
