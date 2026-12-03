package app.smallthings.email.legacy.view

import androidx.core.graphics.ColorUtils
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import smallthingz.ui.components.NativeUiAppearance
import smallthingz.ui.controls.textSurfaceForeground
import smallthingz.ui.components.NativeColorScheme

/** Display defaults for app-generated content and the transparent message reader canvas. */
internal object NativeMessageHtmlTheme {
    private const val READER_GUTTER = "16px"

    private const val TEXT_EDGE_CSS = "[data-email-reader-text-edge] { " +
        "--smallthings-email-text-edge-gutter: $READER_GUTTER; box-sizing: border-box; overflow-wrap: anywhere; }" +
        "[data-email-reader-text-edge=left],[data-email-reader-text-edge=both]{padding-left:$READER_GUTTER!important}" +
        "[data-email-reader-text-edge=right],[data-email-reader-text-edge=both]{padding-right:$READER_GUTTER!important}"

    // Browser paper and ink are the defaults when a sender leaves them unspecified.
    // Authored selectors follow these zero-specificity defaults and remain authoritative.
    val originalReaderCanvas = """
        /*mail-original-paper-v1*/
        $TEXT_EDGE_CSS
        :where(html) { background-color: white; color: black; color-scheme: light; }
        :where(body:not([link]) a:link:not(:active)) { color: #0000ee; }
        :where(body:not([vlink]) a:visited:not(:active)) { color: #551a8b; }
        :where(body:not([alink]) a:active) { color: #ff0000; }
        :where(body:not([marginwidth]):not([leftmargin]):not([rightmargin])) { margin: 0; }
        :where([data-email-reader-prose]) { --smallthings-email-reader-prose-gutter: $READER_GUTTER; margin-inline: 0; box-sizing: border-box; padding-inline: $READER_GUTTER; overflow-wrap: anywhere; }
    """.trimIndent()

    val originalGeneratedCss = """
        body { box-sizing: border-box; margin: 0; padding-inline: $READER_GUTTER; font-family: sans-serif; }
        pre { font-family: inherit; white-space: pre-wrap; overflow-wrap: anywhere; }
    """.trimIndent()

    fun css(colors: NativeColorScheme, quoteBorderVariable: String, readerDarkTheme: Boolean? = null): String = """
        ${if (readerDarkTheme != null) "html" else ":where(html)"} {
          background-color: ${if (readerDarkTheme != null) "transparent" else colors.background.cssColor()};
          color: ${if (readerDarkTheme != null) colors.onSurface.cssColor() else colors.onBackground.cssColor()};
          $quoteBorderVariable: ${colors.outlineVariant.cssColor()};
          ${MessageHtmlThemeSlot.STATUS_COLOR_VARIABLE}: ${colors.pageControls.muted.cssColor()};
        }
        ${readerDarkTheme?.let(::generatedReaderLayout).orEmpty()}
        :where(body:not([link]) a:link:not(:active)) { color: ${colors.primary.cssColor()}; }
        :where(body:not([vlink]) a:visited:not(:active)) { color: ${colors.tertiary.cssColor()}; }
        :where(body:not([alink]) a:active) { color: ${colors.primary.cssColor()}; }
    """.trimIndent()

    private fun generatedReaderLayout(darkTheme: Boolean): String = """
        html { color-scheme: ${if (darkTheme) "dark" else "light"}; }
        body {
          box-sizing: border-box;
          margin: 0;
          padding-inline: $READER_GUTTER;
          font-family: sans-serif;
        }
        pre { font-family: inherit; white-space: pre-wrap; overflow-wrap: anywhere; }
    """.trimIndent()

    private class Canvas(val colors: NativeColorScheme, val css: String)

    @Volatile private var standardCanvas: Canvas? = null
    @Volatile private var darkAuthoredCanvas: Canvas? = null

    /** The transparent reader canvas lets the actual native backdrop draw its surface and grain. */
    fun readerCanvas(colors: NativeColorScheme, darkAuthoredDocument: Boolean = false): String {
        val cached = if (darkAuthoredDocument) darkAuthoredCanvas else standardCanvas
        if (cached != null && cached.colors == colors) return cached.css
        val css = formatReaderCanvas(colors, darkAuthoredDocument)
        val entry = Canvas(colors, css)
        if (darkAuthoredDocument) darkAuthoredCanvas = entry else standardCanvas = entry
        return css
    }

    private fun formatReaderCanvas(colors: NativeColorScheme, darkAuthoredDocument: Boolean): String = """
        $TEXT_EDGE_CSS
        :where(html) { background-color: transparent; color: ${colors.onSurface.cssColor()}; }
        ${if (darkAuthoredDocument) ":where(html[data-email-extended-paper]) { background-color: white; color: black; }" else ""}
        :where(body:not([marginwidth]):not([leftmargin]):not([rightmargin])) { margin: 0; }
        :where([data-email-reader-prose]) { --smallthings-email-reader-prose-gutter: $READER_GUTTER; margin-inline: 0; box-sizing: border-box; padding-inline: $READER_GUTTER; overflow-wrap: anywhere; }
        html[data-email-reader] body[data-email-reader-prose-canvas] { background-color: transparent; color: ${colors.onSurface.cssColor()}; }
        :where([data-email-reader-ink="black"]) { color: black; }
        :where([data-email-reader-ink="white"]) { color: white; }
        ${when {
            colors.background ushr 24 != 0xff -> ""
            darkAuthoredDocument -> whitePaperTreatment(colors)
            else -> "[data-email-reader-light-paper] { background-color: transparent !important; }"
        }}
    """.trimIndent()

    // Keep known opaque paper opaque, including over sender-painted table layers.
    private fun whitePaperTreatment(colors: NativeColorScheme): String {
        // MessageTopView attaches this same page recipe. Use its rendered range including
        // the brightest grain, even when the window background differs from the page surface.
        val page = NativeUiAppearance.Default.backdrops.pageBackground(colors).paintedTextSurface
        return paperCss(colors, page)
    }

    private fun paperCss(colors: NativeColorScheme, page: Long): String {
        val share = accentShare(colors, page)
        val fallback = textSurfaceForeground(page, colors.onSurface)
        val base = if (share == 0) fallback else colors.onSurface
        return """
        :where([data-email-reader-white-paper]) {
          background-color: ${colors.background.cssColor()} !important;
          color: ${colors.onSurface.cssColor()};
        }
        body[data-email-reader-neutral="canvas"], [data-email-reader-neutral="backdrop"] {
          background-color: transparent !important;
          color: ${colors.onSurface.cssColor()} !important;
        }
        [data-email-reader-neutral="paper"] {
          background-color: ${colors.background.cssColor()} !important;
          color: ${colors.onSurface.cssColor()} !important;
        }
        img[data-email-reader-neutral="white-matte"] { background-color: white; color: black; }
        [data-email-reader-neutral="accent"] {
          color: ${fallback.cssColor()} !important;
        }
        @supports (color: color-mix(in srgb, black 50%, white)) {
          [data-email-reader-neutral="accent"] {
            color: color-mix(in srgb, var(--smallthings-email-reader-accent) ${share}%, ${base.cssColor()}) !important;
          }
        }
        [data-email-reader-neutral="ink"] { color: ${colors.onSurface.cssColor()} !important; }
        [data-email-reader-neutral="link"] { color: ${colors.primary.cssColor()} !important; }
        """.trimIndent()
    }

    private fun accentShare(colors: NativeColorScheme, page: Long): Int {
        if (page == 0L || colors.onSurface ushr 24 != 0xff) return 0
        // Black is the darkest possible author ink in an opaque sRGB mix. Checking this
        // lower bound covers every approved accent without reading message data on the UI thread.
        val backgroundLuminance = ColorUtils.calculateLuminance(page.toInt())
        for (share in 60 downTo 20 step 20) {
            val floor = ColorUtils.blendARGB(colors.onSurface, 0xff000000.toInt(), share / 100f)
            val floorLuminance = ColorUtils.calculateLuminance(floor)
            if ((floorLuminance + 0.05) / (backgroundLuminance + 0.05) >= 4.7) return share
        }
        return 0
    }

    private fun Int.cssColor(): String {
        // Android packs ARGB, while eight-digit CSS hex colors put alpha last.
        val rgba = Integer.rotateLeft(this, 8)
        return "#" + Integer.toHexString(rgba).padStart(8, '0')
    }
}
