package app.smallthings.email.legacy.view

import app.smallthings.email.compat.html.cleaner.RenderedMessageCache
import android.content.Context
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.legacy.message.html.MessageHtmlThemeSlot
import org.smallthingz.blitz.EmailHtmlView.LayoutWire
import org.smallthingz.blitz.UnsupportedDocumentException
import org.smallthingz.ui.NativeReaderPalette

/** One immutable source and window palette, resolved on the compact renderer's existing worker. */
internal class NativeReaderProjection(
    val source: String,
    val colors: NativeReaderPalette,
    val dark: Boolean,
    private val quoteVariable: String,
    val originalColors: Boolean = false,
) {
    companion object {
        fun capture(context: Context, source: String, colors: NativeReaderPalette, dark: Boolean, original: Boolean): NativeReaderProjection {
            val quote = "--${context.packageName.replace('.', '-')}__blockquote-default-border-color"
            return NativeReaderProjection(source, colors, dark, quote, original)
        }
    }

    private var requiresExtendedTable = false
    private var resolved: String? = null
    private var aheadOwner: ReaderHtmlCache.ProjectionOwner? = null
    private var aheadEligible: (() -> Boolean)? = null
    private var aheadStored = false
    internal var canonicalAddress: app.smallthings.email.compat.html.cleaner.ProjectionRecord.Address? = null

    /** Worker-only. Source is a verified, complete, local authored root under the same bound as selection. */
    @Synchronized internal fun preparePersistent(owner: ReaderHtmlCache.ProjectionOwner, eligible: () -> Boolean): Boolean {
        if (!eligible() || source.length !in ReaderHtmlCache.SELECTED_PROJECTION_MIN..ReaderHtmlCache.SELECTED_PROJECTION_MAX) return false
        aheadOwner = owner
        aheadEligible = eligible
        try { layoutSource(); return aheadStored } finally { aheadOwner = null; aheadEligible = null }
    }
    internal var selectedOwner: ReaderHtmlCache.ProjectionOwner? = null
    // Volatile publication lets an attached, owned UI pane remember without waiting on a worker.
    private class Completed(val owner: ReaderHtmlCache.ProjectionOwner, val key: ReaderHtmlCache.ProjectionStyle,
        val result: ReaderHtmlCache.ProjectionResult, val ticket: RenderedMessageCache.Ticket?)
    @Volatile private var completed: Completed? = null
    @Volatile private var restoredWire: java.lang.ref.WeakReference<LayoutWire>? = null

    internal fun previousWire(epoch: Long, binding: ReaderHtmlCache.ProjectionOwner): LayoutWire? {
        val value = completed ?: return null
        if (value.owner != binding) return null
        return ReaderHtmlCache.shared.selectedWire(epoch, binding, value.key, source, value.result)
    }

    internal fun hasStoredWire() = completed?.ticket?.let(RenderedMessageCache::hasWire) == true

    internal fun portableWire(epoch: Long, owner: ReaderHtmlCache.ProjectionOwner, width: Int, height: Int,
                              density: Float, scale: Float): LayoutWire? {
        val value = completed ?: return null
        val cache = ReaderHtmlCache.shared
        val ticket = value.ticket ?: run {
            if (!cache.hadCommittedWire(epoch, owner, value.key, source, value.result)) return null
            RenderedMessageCache.ticket(owner, value.key, source) ?: return null
        }
        if (value.owner != owner || epoch != cache.currentWireEpoch() || !cache.ownsSelectedSource(owner,source)) return null
        return RenderedMessageCache.readWire(ticket,width,height,density,scale,dark)?.takeIf {
            epoch == cache.currentWireEpoch() && cache.ownsSelectedSource(owner,source)
        }?.also {
            restoredWire = java.lang.ref.WeakReference(it)
        }
    }

    internal fun rememberSelected(owner: ReaderHtmlCache.ProjectionOwner, wire: LayoutWire? = null, epoch: Long = -1L, scale: Float = 1f) {
        val value = completed ?: return
        if (value.owner != owner) return
        ReaderHtmlCache.shared.rememberSelectedResult(owner, value.key, source, value.result)
        if (wire != null) {
            ReaderHtmlCache.shared.rememberSelectedWire(epoch, owner, value.key, source, value.result, wire)
            if (restoredWire?.get() !== wire && epoch == ReaderHtmlCache.shared.currentWireEpoch() && ReaderHtmlCache.shared.ownsSelectedSource(owner,source)) {
                value.ticket?.let { RenderedMessageCache.offerWire(it,wire,scale) }
            }
        }
    }

    private var readOnly = false
    @Synchronized internal fun confirmedReadOnly(owner: ReaderHtmlCache.ProjectionOwner): String {
        readOnly = true
        selectedOwner = owner
        // A confirmed worker can prepare the V3 wire. Only the selected view may commit its measured grid.
        return layoutSource()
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
        val owner = (selectedOwner ?: aheadOwner)?.takeUnless { generated }
        val style = owner?.let { ReaderHtmlCache.ProjectionStyle(dark, originalColors, colors.background,
            colors.onSurface, colors.onSurfaceVariant, colors.primary, quoteVariable, canvas) }
        var diskTicket: RenderedMessageCache.Ticket? = null
        if (owner != null && style != null) {
            val memory = selectedOwner?.let { ReaderHtmlCache.shared.selectedResult(it, style, source) }
            if ((memory == null || readOnly) && (aheadOwner != null || ReaderHtmlCache.shared.ownsSelectedSource(owner, source))) {
                diskTicket = RenderedMessageCache.ticket(owner, style, source)
            }
            val cached = memory ?: diskTicket?.let(RenderedMessageCache::read)
            cached?.let {
                RenderedMessageCache.observeForQa?.invoke(when {
                    memory != null -> "memory-hit"
                    aheadOwner != null -> "ahead-hit"
                    else -> "disk-hit"
                })
                aheadStored = true
                requiresExtendedTable = cached.tableRowSpan
                resolved = cached.html
                completed = Completed(owner, style, cached, diskTicket)
                return cached.html
            }
        }
        val authored = if (generated) source else {
            val rowSpan = BooleanArray(1)
            AuthoredNewsletterTheme.project(
                source, dark, colors.background, colors.onSurface, colors.onSurfaceVariant, colors.primary, originalColors, rowSpan,
            ).also { requiresExtendedTable = rowSpan[0] }
        }
        return MessageHtmlThemeSlot.projectReader(authored, canvas) {
            if (originalColors) NativeMessageHtmlTheme.originalGeneratedCss else NativeMessageHtmlTheme.css(colors, quoteVariable, dark)
        }.also { html ->
            resolved = html
            if (owner != null && style != null && html.length <= ReaderHtmlCache.SELECTED_PROJECTION_OUTPUT_MAX) {
                val result = ReaderHtmlCache.ProjectionResult(html, requiresExtendedTable)
                completed = Completed(owner, style, result, diskTicket)
                diskTicket?.let { ticket ->
                    val eligible = aheadEligible
                    if (readOnly) return@let
                    if (eligible == null) RenderedMessageCache.offer(ticket, result)
                    else aheadStored = RenderedMessageCache.storeAhead(ticket, result, canonicalAddress, source, eligible)
                }
            }
        }
    }
}
