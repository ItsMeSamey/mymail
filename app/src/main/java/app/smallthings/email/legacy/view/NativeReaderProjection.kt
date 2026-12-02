package app.smallthings.email.legacy.view

import android.content.Context
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import org.smallthingz.blitz.EmailHtmlView.LayoutWire
import org.smallthingz.blitz.MailDom
import org.smallthingz.blitz.UnsupportedDocumentException
import smallthingz.ui.components.NativeColorScheme

/** One immutable source and window palette, resolved on the compact renderer's existing worker. */
internal class NativeReaderProjection(
    val source: String,
    val colors: NativeColorScheme,
    val dark: Boolean,
    private val quoteVariable: String,
    val originalColors: Boolean = false,
) {
    companion object {
        fun capture(context: Context, source: String, colors: NativeColorScheme, dark: Boolean, original: Boolean): NativeReaderProjection {
            val quote = "--${context.packageName.replace('.', '-')}__blockquote-default-border-color"
            return NativeReaderProjection(source, colors, dark, quote, original)
        }
    }

    private var requiresExtendedTable = false
    private var resolved: String? = null
    internal var selectedOwner: ReaderHtmlCache.ProjectionOwner? = null
    // Volatile publication lets an attached, owned UI pane remember without waiting on a worker.
    private class Completed(val owner: ReaderHtmlCache.ProjectionOwner, val key: ReaderHtmlCache.ProjectionStyle,
        val result: ReaderHtmlCache.ProjectionResult)
    @Volatile private var completed: Completed? = null

    internal fun previousWire(epoch: Long, binding: ReaderHtmlCache.ProjectionOwner): LayoutWire? {
        val value = completed ?: return null
        if (value.owner != binding) return null
        return ReaderHtmlCache.shared.selectedWire(epoch, binding, value.key, source, value.result)
    }

    internal fun rememberSelected(owner: ReaderHtmlCache.ProjectionOwner, wire: LayoutWire? = null, epoch: Long = -1L) {
        val value = completed ?: return
        if (value.owner != owner) return
        ReaderHtmlCache.shared.rememberSelectedResult(owner, value.key, source, value.result)
        if (wire != null) ReaderHtmlCache.shared.rememberSelectedWire(epoch, owner, value.key, source, value.result, wire)
    }

    @Synchronized fun compactSource(): String {
        val html = layoutSource()
        if (requiresExtendedTable) throw UnsupportedDocumentException.tableRowSpan()
        return html
    }

    @Synchronized fun layoutSource(): String {
        resolved?.let { return it }
        val generated = MessageHtmlThemeSlot.isGeneratedReaderDocument(source)
        val canvas = if (originalColors) NativeMessageHtmlTheme.originalReaderCanvas else {
            val surface = if (!generated && colors.background ushr 24 == 255) {
                "/*mail-reader-surface:" + (colors.background and 0xffffff).toString(16).padStart(6, '0') + "*/"
            } else ""
            surface + NativeMessageHtmlTheme.readerCanvas(colors, dark && !generated)
        }
        val owner = selectedOwner?.takeUnless { generated }
        val style = owner?.let { ReaderHtmlCache.ProjectionStyle(dark, originalColors, colors.background,
            colors.onSurface, colors.onSurfaceVariant, colors.primary, quoteVariable, canvas) }
        if (owner != null && style != null) {
            ReaderHtmlCache.shared.selectedResult(owner, style, source)?.let { cached ->
                requiresExtendedTable = cached.tableRowSpan
                resolved = cached.html
                completed = Completed(owner, style, cached)
                return cached.html
            }
        }
        val authored = if (generated) source else AuthoredNewsletterTheme.project(
            source, dark, colors.background, colors.onSurface, colors.onSurfaceVariant, colors.primary, originalColors,
        ) { elements -> requiresExtendedTable = MailDom.hasUnsupportedTableRows(elements) }
        return MessageHtmlThemeSlot.projectReader(authored, canvas) {
            if (originalColors) NativeMessageHtmlTheme.originalGeneratedCss else NativeMessageHtmlTheme.css(colors, quoteVariable, dark)
        }.also { html ->
            resolved = html
            if (owner != null && style != null && html.length <= ReaderHtmlCache.SELECTED_PROJECTION_OUTPUT_MAX) {
                completed = Completed(owner, style, ReaderHtmlCache.ProjectionResult(html, requiresExtendedTable))
            }
        }
    }
}
