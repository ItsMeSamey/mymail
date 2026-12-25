package app.smallthings.email.android

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.Spanned
import android.text.style.ClickableSpan
import android.view.View
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.core.android.webkit.WebViewConfig
import app.smallthings.email.legacy.view.NativeMessageBodyView
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeMailBodyAccessibilityTest {
    private val target = "https://example.invalid/receipt"
    private val html = """<p>📨 مرحبا <a href="$target">Receipt</a></p>
        <img src="https://example.invalid/logo" alt="Company logo">
        <table><tr><td>火曜日</td><td>09:30</td></tr><tr><td>Wednesday</td><td>12:20</td></tr></table>
        <p style="display:none">Hidden content</p><script>bad()</script><a href="file:///blocked">File</a>"""

    private fun reader(scale: Float): NativeMessageBodyView {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(base.resources.configuration).apply { fontScale = scale }
        return NativeMessageBodyView(base.createConfigurationContext(config))
    }

    @Test fun ordinaryMessageUsesNativeFormattingAndRetiresLinkActions() {
        val view = readerMain { reader(1f) }
        val ready = CountDownLatch(1)
        val links = mutableListOf<String>()
        try {
            readerMain {
                view.setLinkListener { links.add(it) }
                val source = """<html><head></head><body><p><b>Hi 📨</b> <a href="$target">Receipt</a></p></body></html>"""
                view.displayExtended(source, WebViewConfig(false, true, 100), null, { null }, false, { true }, {}) {
                    if (it == null) ready.countDown()
                }
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            readerMain {
                val label = view.getChildAt(0) as TextView
                val text = label.text as Spanned
                assertTrue(label.isTextSelectable)
                assertTrue(text.contains("Hi 📨"))
                assertTrue(text.getSpans(0, text.length, android.text.style.StyleSpan::class.java).isNotEmpty())
                val link = text.getSpans(0, text.length, ClickableSpan::class.java).single()
                link.onClick(label)
                view.retire()
                link.onClick(label)
                assertEquals(listOf(target), links)
            }
        } finally { readerMain { view.retire() } }
    }

    @Test fun readableFallbackKeepsUnicodeAltTextAndOnlyLiveApprovedLinks() {
        val view = readerMain { reader(2f) }
        val ready = CountDownLatch(1)
        val links = mutableListOf<String>()
        try {
            readerMain {
                view.setLinkListener { links.add(it) }
                view.displayReadable(html, WebViewConfig(true, true, 100), { true }, {}) { ready.countDown() }
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            readerMain {
                val width = (240 * view.resources.displayMetrics.density).roundToInt()
                view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                view.layout(0, 0, width, view.measuredHeight)
                val label = view.getChildAt(0) as TextView
                assertTrue(label.isTextSelectable)
                assertTrue(label.lineCount > 1)
                if (InstrumentationRegistry.getArguments().getString("mailRendererFrames") == "true") {
                    val frame = Bitmap.createBitmap(width, view.height, Bitmap.Config.ARGB_8888)
                    try {
                        view.draw(Canvas(frame))
                        val directory = File(view.context.cacheDir, "synthetic-native-reader-frames")
                        check(directory.isDirectory || directory.mkdirs())
                        File(directory, "readable-unicode.png").outputStream().use {
                            check(frame.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }
                    } finally { frame.recycle() }
                }
                val accessible = label.createAccessibilityNodeInfo().text.toString()
                for (part in listOf("📨", "مرحبا", "Receipt", "Company logo", "火曜日", "09:30", "Wednesday", "12:20")) {
                    assertTrue(part, accessible.contains(part))
                }
                assertFalse(accessible.contains("Hidden content") || accessible.contains("bad()"))
                val text = label.text as Spanned
                val link = text.getSpans(0, text.length, ClickableSpan::class.java).single()
                assertEquals("Receipt", text.subSequence(text.getSpanStart(link), text.getSpanEnd(link)).toString().trim())
                link.onClick(label)
                view.retire()
                link.onClick(label)
                assertEquals(listOf(target), links)
            }
        } finally { readerMain { view.retire() } }
    }

    @Test fun passivePreviewHasNoInteractiveSpansOrBrowserAndSupersedesOldCallbacks() {
        val view = readerMain { reader(1f) }
        val ready = CountDownLatch(1)
        var obsolete = false
        try {
            readerMain {
                view.configure(WebViewConfig(false, true, 100))
                view.displayPreview("<p>Retired message</p>") { obsolete = true }
                view.displayPreview(html) { ready.countDown() }
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            readerMain {
                assertFalse(obsolete)
                assertNotNull(view.committedPreview)
                assertEquals(1, view.childCount)
                val label = view.getChildAt(0) as TextView
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, label.importantForAccessibility)
                assertFalse(label.isTextSelectable)
                assertTrue(label.text.contains("Company logo"))
                assertFalse(label.text.contains("Retired message"))
                val text = label.text as? Spanned
                assertTrue(text == null || text.getSpans(0, text.length, ClickableSpan::class.java).isEmpty())
                val gutter = (16 * view.resources.displayMetrics.density).roundToInt()
                assertEquals(gutter, label.paddingStart)
                assertEquals(gutter, label.paddingEnd)
                view.retire()
                assertFalse(view.hasPreview)
                assertNull(view.committedPreview)
                assertEquals(0, view.childCount)
            }
        } finally { readerMain { view.retire() } }
    }
}
