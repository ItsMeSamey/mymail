package app.smallthings.email.android

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.text.Spanned
import android.text.style.ClickableSpan
import android.text.style.ImageSpan
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Test
import org.junit.runner.RunWith
import org.smallthingz.blitz.EmailHtmlView

/** End-to-end device counterpart of the host projection fixture. Uses the packaged Android JNI library. */
@RunWith(AndroidJUnit4::class)
class NativeMailBodyAccessibilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun narrowLightLinkedTextAndDecodedImageExposeSemantics() = exercise(1f, false)
    @Test fun narrowDarkDoubleTextKeepsUnicodeAndTheTableRows() = exercise(2f, true)

    private fun exercise(scale: Float, dark: Boolean) {
        val base = instrumentation.targetContext
        val config = Configuration(base.resources.configuration).apply {
            fontScale = scale
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
        }
        val context = base.createConfigurationContext(config)
        val width = (320 * context.resources.displayMetrics.density).toInt()
        val background = if (dark) "#191a20" else "#ffffff"
        val foreground = if (dark) "#ffffff" else "#171820"
        val html = """
            <html><head><style>
            body { margin: 0; padding: 12px; color: $foreground; background: $background; font-size:16px }
            p { margin:0 0 8px 0 } table { border-collapse: collapse } .irrelevant { display:none }
            </style></head><body>
            <p>Tuesday · 東京 · שלום. Open <a href="https://example.invalid/train">platform details</a>
            with your <img src="cid:boarding" alt="Boarding pass" width="16" height="16">.</p>
            <p dir="rtl" lang="he">שלום רכבת</p>
            <pre>Gate  14
              Track 3</pre>
            <table><tr><th>Station</th><th>Time</th></tr><tr><td>Central</td><td>09:30</td></tr></table>
            <p class="irrelevant">Hidden filler</p></body></html>
        """.trimIndent()
        val document = EmailHtmlView.prepare(context, html, width, width * 2, dark)
        val image = ByteArrayOutputStream().use { stream ->
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.rgb(42, 131, 77))
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
            } finally { bitmap.recycle() }
            stream.toByteArray()
        }
        lateinit var view: EmailHtmlView
        lateinit var pendingParagraph: TextView
        val opened = mutableListOf<String>()
        onMain {
            view = EmailHtmlView(context)
            view.setLinkListener { opened += it }
            view.setDocument(document, emptyMap())
            measure(view, width)
            fun texts() = view.tree().filterIsInstance<TextView>().toList()
            assertThat(texts().any { "Boarding pass" in it.text.toString() }).isTrue()
            view.setDocument(document, mapOf("cid:boarding" to image))
            measure(view, width)
            pendingParagraph = texts().single { "Tuesday" in it.text.toString() }
        }
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var hasDecodedImage = false
        while (!hasDecodedImage && SystemClock.elapsedRealtime() < deadline) {
            onMain {
                val text = pendingParagraph.text as Spanned
                hasDecodedImage = text.getSpans(0, text.length, ImageSpan::class.java).isNotEmpty()
            }
            if (!hasDecodedImage) SystemClock.sleep(10)
        }
        assertThat(hasDecodedImage, "Decoded image must arrive on the same paragraph").isTrue()
        onMain {
            measure(view, width)
            val nodes = view.tree().filterIsInstance<TextView>().toList()
            val paragraph = nodes.single { "Tuesday" in it.text.toString() }
            val spans = paragraph.text as Spanned
            val picture = spans.getSpans(0, spans.length, ImageSpan::class.java).single()
            val alt = spans.subSequence(spans.getSpanStart(picture), spans.getSpanEnd(picture)).toString()
            assertThat(alt).isEqualTo("Boarding pass")
            assertThat(paragraph.isTextSelectable).isTrue()
            assertThat(paragraph.createAccessibilityNodeInfo().text.toString().contains("Boarding pass")).isTrue()
            val link = spans.getSpans(0, spans.length, ClickableSpan::class.java).single()
            val offset = spans.getSpanStart(link) + 2
            val line = paragraph.layout.getLineForOffset(offset)
            val x = paragraph.totalPaddingLeft + paragraph.layout.getPrimaryHorizontal(offset)
            val y = paragraph.totalPaddingTop + (paragraph.layout.getLineTop(line) + paragraph.layout.getLineBottom(line)) / 2f
            val start = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val tap = MotionEvent.obtain(start, start + action, action, x, y, 0)
                try { paragraph.dispatchTouchEvent(tap) } finally { tap.recycle() }
            }
            assertThat(opened).isEqualTo(listOf("https://example.invalid/train"))
            assertThat(nodes.any { "Gate  14" in it.text.toString() && "\n" in it.text.toString() }).isTrue()
            assertThat(nodes.any { it.textDirection == View.TEXT_DIRECTION_RTL && "רכבת" in it.text.toString() }).isTrue()
            assertThat(nodes.any { "Hidden filler" in it.text.toString() }).isFalse()
            val table = view.tree().filterIsInstance<TableLayout>().single()
            assertThat(table.tree().filterIsInstance<TableRow>().count()).isEqualTo(2)
            assertThat(view.tree().none { it is android.webkit.WebView }).isTrue()
            val darkPixels = Color.parseColor(foreground)
            val ink = Bitmap.createBitmap(width, view.height, Bitmap.Config.ARGB_8888)
            try {
                ink.eraseColor(Color.parseColor(background))
                view.draw(Canvas(ink))
                val pixels = IntArray(ink.width * ink.height)
                ink.getPixels(pixels, 0, ink.width, 0, 0, ink.width, ink.height)
                assertThat(pixels.count { it == darkPixels } > 10).isTrue()
                saveIfRequested(context, ink, if (dark) "jni-mail-dark-2x.png" else "jni-mail-light.png")
            } finally { ink.recycle() }
        }
    }

    @Test fun oversizedSourceFailsExplicitlyAndSubsequentSmallDocumentStillRenders() {
        val context = instrumentation.targetContext
        val error = runCatching { EmailHtmlView.prepare(context, "x".repeat(1_048_577), 320, 640, false) }.exceptionOrNull()
        assertThat(error is IllegalArgumentException).isTrue()
        val next = EmailHtmlView.prepare(context, "<p>Next message</p>", 320, 640, false)
        onMain {
            val reader = EmailHtmlView(context)
            reader.setDocument(next, emptyMap())
            measure(reader, 320)
            assertThat(reader.tree().filterIsInstance<TextView>().any { it.text.toString() == "Next message" }).isTrue()
        }
    }

    private fun onMain(check: () -> Unit) {
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync { result = runCatching(check) }
        checkNotNull(result).getOrThrow()
    }

    private fun measure(view: View, width: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        view.layout(0, 0, width, view.measuredHeight)
    }

    private fun View.tree(): Sequence<View> = sequence {
        yield(this@tree)
        if (this@tree is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).tree())
    }

    private fun saveIfRequested(context: Context, bitmap: Bitmap, name: String) {
        if (InstrumentationRegistry.getArguments().getString("mailRendererFrames") != "true") return
        val dir = File(context.cacheDir, "synthetic-native-reader-frames")
        check(dir.isDirectory || dir.mkdirs())
        File(dir, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }
}
