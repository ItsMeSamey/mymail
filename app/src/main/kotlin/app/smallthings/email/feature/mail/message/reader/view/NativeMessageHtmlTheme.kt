package app.smallthings.email.legacy.view

import androidx.core.graphics.ColorUtils
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import org.smallthingz.ui.NativeReaderPalette

/** Display defaults for app-generated content and the transparent message reader canvas. */
internal object NativeMessageHtmlTheme {
    val originalReaderCanvas = MessageHtmlThemeSlot.originalCanvas()
    val originalGeneratedCss = MessageHtmlThemeSlot.originalGenerated()

    fun css(colors: NativeReaderPalette, quoteBorderVariable: String, readerDarkTheme: Boolean? = null): String =
        MessageHtmlThemeSlot.paletteSheet(readerDarkTheme != null, readerDarkTheme == true, colors.background,
            if (readerDarkTheme != null) colors.onSurface else colors.onBackground, colors.outlineVariant,
            colors.onSurfaceVariant, colors.primary, colors.tertiary, quoteBorderVariable).trimIndent()

    private class Canvas(val colors: NativeReaderPalette, val css: String)

    @Volatile private var standardCanvas: Canvas? = null
    @Volatile private var darkAuthoredCanvas: Canvas? = null

    /** The transparent reader canvas lets the actual native backdrop draw its surface and grain. */
    fun readerCanvas(colors: NativeReaderPalette, darkAuthoredDocument: Boolean = false): String {
        val cached = if (darkAuthoredDocument) darkAuthoredCanvas else standardCanvas
        if (cached != null && cached.colors == colors) return cached.css
        val page = if (darkAuthoredDocument && colors.background ushr 24 == 255) colors.pageInk() else 0L
        val css = MessageHtmlThemeSlot.canvasSheet(darkAuthoredDocument, colors.background, colors.onSurface,
            colors.primary, page.toInt(), accentShare(colors, (page ushr 32).toInt()))
        val entry = Canvas(colors, css)
        if (darkAuthoredDocument) darkAuthoredCanvas = entry else standardCanvas = entry
        return css
    }

    private fun accentShare(colors: NativeReaderPalette, page: Int): Int {
        if (page == 0 || colors.onSurface ushr 24 != 0xff) return 0
        // Black is the darkest possible author ink in an opaque sRGB mix. Checking this
        // lower bound covers every approved accent without reading message data on the UI thread.
        val backgroundLuminance = ColorUtils.calculateLuminance(page)
        for (share in 60 downTo 20 step 20) {
            val floor = ColorUtils.blendARGB(colors.onSurface, 0xff000000.toInt(), share / 100f)
            val floorLuminance = ColorUtils.calculateLuminance(floor)
            if ((floorLuminance + 0.05) / (backgroundLuminance + 0.05) >= 4.7) return share
        }
        return 0
    }
}
