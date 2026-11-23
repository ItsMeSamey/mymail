package app.smallthings.email.legacy.view

import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import java.util.Locale
import smallthingz.ui.components.NativeColorScheme

/**
 * Defaults for explicitly admitted escaped plain text and app status only.
 * Sender HTML, signatures and quote previews never receive this style or its native canvas.
 */
internal object NativeMessageHtmlTheme {
    fun css(colors: NativeColorScheme, quoteBorderVariable: String): String = """
        :where(html) {
          background-color: ${colors.background.cssColor()};
          color: ${colors.onBackground.cssColor()};
          $quoteBorderVariable: ${colors.outlineVariant.cssColor()};
          ${MessageHtmlThemeSlot.STATUS_COLOR_VARIABLE}: ${colors.pageControls.muted.cssColor()};
        }
        :where(body:not([link]) a:link:not(:active)) { color: ${colors.primary.cssColor()}; }
        :where(body:not([vlink]) a:visited:not(:active)) { color: ${colors.tertiary.cssColor()}; }
        :where(body:not([alink]) a:active) { color: ${colors.primary.cssColor()}; }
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
