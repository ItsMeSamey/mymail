package app.smallthings.email.legacy.view

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.TextView
import androidx.core.view.descendants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.smallthings.email.android.R
import app.smallthings.email.compat.html.cleaner.HtmlProcessor
import app.smallthings.email.core.common.mail.html.HtmlSettings
import app.smallthings.email.core.ui.theme.api.nativeColorScheme
import app.smallthings.email.feature.mail.message.reader.api.css.CssClassNameProvider
import app.smallthings.email.legacy.message.html.DisplayHtml
import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import org.jsoup.Jsoup
import org.junit.Test
import org.junit.runner.RunWith
import org.smallthingz.blitz.EmailHtmlView
import org.smallthingz.blitz.MessageBodyView

/** Exercises real selected and passive Mail submissions, native CSS resolution and the drawn Android result. */
@RunWith(AndroidJUnit4::class)
class NativeReaderPaletteContractTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val display = DisplayHtml(HtmlSettings(false, false), object : CssClassNameProvider {
        override val defaultNamespaceClassName = "mail"
        override val rootClassName = "mail-root"
        override val mainContentClassName = "mail-main"
        override val plainTextMessagePreClassName = "mail-plain"
        override val signatureClassName = "mail-signature"
    }, emptyList())
    private val cleaner = HtmlProcessor(setOf("mail"), display)

    @Test fun darkRecognizedPaperChangesAndAuthoredPanelKeepsItsPaintAndInsets() {
        val html = cleaner.processForDisplay(
            """
            <html><head><meta name="color-scheme" content="light dark"></head><body>
            <table width="100%" bgcolor="#fafafa" cellpadding="0" cellspacing="0">
            <tr><td id="paper" style="background-color:rgb(255, 255, 255); padding:16px 20px; color:#222">
            <p id="ink" style="color:#333;line-height:1.5">Order confirmation</p></td></tr>
            <tr><td id="brand" style="background:#183657;color:#fff;padding:4px 24px">Brand footer</td></tr>
            </table></body></html>
            """.trimIndent(),
        )
        val clean = Jsoup.parse(html)
        assertThat(clean.getElementById("paper")!!.attr("data-email-reader-neutral")).isEqualTo("paper")
        assertThat(clean.getElementById("ink")!!.attr("data-email-reader-neutral")).isEqualTo("ink")
        assertThat(!clean.getElementById("brand")!!.hasAttr("data-email-reader-neutral")).isTrue()
        renderBoth(html, dark = true, frameName = "newsletter") { view, frame ->
            val palette = view.context.nativeColorScheme()
            fun pixels(label: String, foreground: Int, background: Int) {
                val rect = rectFor(view, label)
                var paper = 0
                var ink = 0
                for (y in rect.top until rect.bottom) for (x in rect.left until rect.right) {
                    when (frame.getPixel(x, y)) {
                        background -> paper++
                        foreground -> ink++
                    }
                }
                assertThat(paper > 25, "Missing substrate for " + label).isTrue()
                assertThat(ink > 2, "Missing ink for " + label).isTrue()
            }
            pixels("Order confirmation", palette.onSurface, palette.background)
            pixels("Brand footer", Color.WHITE, Color.rgb(24, 54, 87))
            val brand = rectFor(view, "Brand footer")
            val expected = (24 * view.resources.displayMetrics.density).roundToInt()
            assertThat(abs(brand.left - expected) <= 1, "Sender's left inset").isTrue()
        }
    }

    @Test fun generatedAndCleanedProseHaveSixteenPixelCssGuttersOnBothSides() {
        val authored = cleaner.processForDisplay("<p>Visible prose</p>")
        assertThat(Jsoup.parse(authored).select("[data-email-reader-prose]").isNotEmpty()).isTrue()
        val generated = display.wrapPlainTextForReader("<pre>Visible prose</pre>")
        for ((label, source) in listOf("authored" to authored, "generated" to generated)) {
            for (dark in listOf(false, true)) {
                renderBoth(source, dark, label) { view, _ ->
                    val rect = rectFor(view, "Visible prose")
                    val expected = (16 * view.resources.displayMetrics.density).roundToInt()
                    assertThat(abs(rect.left - expected) <= 1, "Left inset ${rect.left}, expected $expected").isTrue()
                    assertThat(abs(view.width - rect.right - expected) <= 1,
                        "Right inset ${view.width - rect.right}, expected $expected").isTrue()
                }
            }
        }
    }

    @Test fun originalColorsKeepReaderGutterForInlineZeroPadding() {
        val label = "Gutter witness"
        val source = cleaner.processForDisplay("<body style='margin:0;padding:0'>$label</body>")
        renderBoth(source, dark = true, frameName = "original-zero", originalColors = true) { view, frame ->
            val text = rectFor(view, label)
            val density = view.resources.displayMetrics.density
            val gutter = (16 * density).roundToInt()
            assertThat(abs(text.left - gutter) <= 1, "Original left gutter").isTrue()
            assertThat(abs(view.width - text.right - gutter) <= 1, "Original right gutter").isTrue()
            val firstInk = (0 until frame.width).first { x ->
                (text.top until text.bottom).any { y ->
                    val color = frame.getPixel(x, y)
                    Color.red(color) < 128 && Color.green(color) < 128 && Color.blue(color) < 128
                }
            }
            assertThat(firstInk in (gutter - 1)..(gutter + (3 * density).roundToInt()), "First painted glyph").isTrue()
        }
    }

    private fun renderBoth(
        source: String,
        dark: Boolean,
        frameName: String,
        originalColors: Boolean = false,
        verify: (EmailHtmlView, Bitmap) -> Unit,
    ) {
        val base = instrumentation.targetContext
        val config = Configuration(base.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
        }
        val context = ContextThemeWrapper(base.createConfigurationContext(config),
            if (dark) R.style.Theme2_Main_Dark else R.style.Theme2_Main_Light)
        val width = (320 * context.resources.displayMetrics.density).roundToInt()
        var selectedPixels: IntArray? = null
        for (preview in listOf(false, true)) {
            // Unattached views record the normal production request without launching an activity.
            val request = onMain {
                val view = NativeMessageBodyView(context)
                view.configure(WebViewConfig(dark, true, 100), originalColors)
                if (preview) view.displayPreview(source) {} else view.display(source, null, { null }, false) {}
                val field = MessageBodyView::class.java.getDeclaredField("message").apply { isAccessible = true }
                checkNotNull(field.get(view)).also { view.retire() }
            }
            // Execute the same worker-owned projection supplier the native producer calls before JNI.
            val method = request.javaClass.getDeclaredMethod("layoutSource").apply { isAccessible = true }
            val projected = method.invoke(request) as String
            val document = EmailHtmlView.prepare(context, projected, width, width * 2, dark)
            onMain {
                val reader = EmailHtmlView(context)
                reader.setDocument(document, emptyMap())
                reader.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
                reader.layout(0, 0, width, reader.measuredHeight)
                val frame = Bitmap.createBitmap(width, reader.height, Bitmap.Config.ARGB_8888)
                try {
                    frame.eraseColor(Color.MAGENTA)
                    reader.draw(Canvas(frame))
                    verify(reader, frame)
                    val pixels = IntArray(frame.width * frame.height)
                    frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
                    if (preview) assertThat(pixels.contentEquals(selectedPixels), "Staged body differs from selected body").isTrue()
                    else selectedPixels = pixels
                    if (!preview && InstrumentationRegistry.getArguments().getString("mailRendererFrames") == "true") {
                        val dir = File(context.cacheDir, "synthetic-native-reader-frames").apply { mkdirs() }
                        val mode = if (dark) "dark" else "light"
                        File(dir, "jni-$frameName-$mode.png").outputStream().use {
                            check(frame.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }
                    }
                } finally { frame.recycle() }
            }
        }
    }

    private fun rectFor(view: EmailHtmlView, label: String): Rect {
        val text = view.descendants.filterIsInstance<TextView>().single { it.text.toString() == label }
        return Rect(0, 0, text.width, text.height).also { view.offsetDescendantRectToMyCoords(text, it) }
    }

    private fun <T> onMain(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }
}
