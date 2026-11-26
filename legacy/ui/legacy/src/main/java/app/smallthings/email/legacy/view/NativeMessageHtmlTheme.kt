package app.smallthings.email.legacy.view

import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import java.util.Locale
import smallthingz.ui.components.NativeColorScheme

/** Display defaults for app-generated content and the transparent message reader canvas. */
internal object NativeMessageHtmlTheme {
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
          padding: 0 16px;
          font-family: sans-serif;
        }
        pre { font-family: inherit; }
    """.trimIndent()

    /** The transparent reader canvas lets the actual native backdrop draw its surface and grain. */
    fun readerCanvas(colors: NativeColorScheme, darkAuthoredDocument: Boolean = false): String = """
        :where(html) { background-color: transparent; color: ${colors.onSurface.cssColor()}; }
        :where(body) { margin: 0; }
        :where([data-email-reader-ink="black"]) { color: black; }
        :where([data-email-reader-ink="white"]) { color: white; }
        ${if (darkAuthoredDocument && colors.background ushr 24 == 0xff) whitePaperTreatment(colors) else ""}
    """.trimIndent()

    // Keep known opaque paper opaque, including over sender-painted table layers.
    private fun whitePaperTreatment(colors: NativeColorScheme): String = """
        :where([data-email-reader-white-paper]) {
          background-color: ${colors.background.cssColor()} !important;
          color: ${colors.onSurface.cssColor()};
        }
    """.trimIndent()

    private fun Int.cssColor(): String = String.format(
        Locale.ROOT,
        "#%02x%02x%02x%02x",
        (this ushr 16) and 0xff,
        (this ushr 8) and 0xff,
        this and 0xff,
        (this ushr 24) and 0xff,
    )
}
