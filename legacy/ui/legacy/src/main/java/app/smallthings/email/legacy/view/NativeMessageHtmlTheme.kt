package app.smallthings.email.legacy.view

import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import smallthingz.ui.components.NativeColorScheme

/** Display defaults for app-generated content and the transparent message reader canvas. */
internal object NativeMessageHtmlTheme {
    private const val READER_GUTTER = "16px"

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

    /** The transparent reader canvas lets the actual native backdrop draw its surface and grain. */
    fun readerCanvas(colors: NativeColorScheme, darkAuthoredDocument: Boolean = false): String = """
        :where(html) { background-color: transparent; color: ${colors.onSurface.cssColor()}; }
        :where(body:not([marginwidth]):not([leftmargin]):not([rightmargin])) { margin: 0; }
        :where(body[data-email-reader-prose]) { --smallthings-email-reader-prose-gutter: $READER_GUTTER; margin-inline: 0; box-sizing: border-box; padding-inline: $READER_GUTTER; overflow-wrap: anywhere; }
        html[data-email-reader] body[data-email-reader-prose-canvas] { background-color: transparent; color: ${colors.onSurface.cssColor()}; }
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
        body[data-email-reader-neutral="canvas"], [data-email-reader-neutral="backdrop"] {
          background-color: transparent !important;
          color: ${colors.onSurface.cssColor()} !important;
        }
        [data-email-reader-neutral="paper"] {
          background-color: ${colors.background.cssColor()} !important;
          color: ${colors.onSurface.cssColor()} !important;
        }
        [data-email-reader-neutral="ink"] { color: ${colors.onSurface.cssColor()} !important; }
        [data-email-reader-neutral="link"] { color: ${colors.primary.cssColor()} !important; }
    """.trimIndent()

    private fun Int.cssColor(): String {
        // Android packs ARGB, while eight-digit CSS hex colors put alpha last.
        val rgba = Integer.rotateLeft(this, 8)
        return "#" + Integer.toHexString(rgba).padStart(8, '0')
    }
}
