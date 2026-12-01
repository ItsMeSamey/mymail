package app.smallthings.email.legacy.view

import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import smallthingz.ui.components.NativeColorScheme

/** One immutable source and window palette, resolved on the compact renderer's existing worker. */
internal class NativeReaderProjection(
    val source: String,
    val colors: NativeColorScheme,
    val dark: Boolean,
    private val quoteVariable: String,
) {
    private var resolved: String? = null

    @Synchronized fun layoutSource(): String {
        resolved?.let { return it }
        val generated = MessageHtmlThemeSlot.isGeneratedReaderDocument(source)
        val canvas = NativeMessageHtmlTheme.readerCanvas(colors, dark && !generated)
        return MessageHtmlThemeSlot.projectReader(source, canvas) {
            NativeMessageHtmlTheme.css(colors, quoteVariable, dark)
        }.also { resolved = it }
    }
}
