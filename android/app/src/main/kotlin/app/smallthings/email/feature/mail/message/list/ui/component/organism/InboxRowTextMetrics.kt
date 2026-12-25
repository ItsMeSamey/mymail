package app.smallthings.email.feature.mail.message.list.ui.component.organism

import android.content.Context
import smallthingz.ui.text.NativeEditorTextMetrics
import smallthingz.ui.text.NativeTypographyMetrics
import smallthingz.ui.text.resolveEditorMetrics
import smallthingz.ui.unit.Density

private val rowMetrics = ThreadLocal.withInitial { InboxRowTextMetrics() }

internal fun inboxRowTextMetrics(context: Context, sizeSp: Float, lineSp: Float) =
    rowMetrics.get().resolve(context, sizeSp, lineSp)

/** Reuse the Kotlin UI font converter without retaining Resources or a View. */
internal class InboxRowTextMetrics {
    private data class Entry(
        val density: Int, val fontScale: Int, val size: Int, val line: Int,
        val metrics: NativeEditorTextMetrics,
    )

    private val entries = arrayOfNulls<Entry>(8)
    private var next = 0

    fun resolve(context: Context, sizeSp: Float, lineSp: Float): NativeEditorTextMetrics {
        val resources = context.resources
        // Include the exact scale: the converter caches nonlinear curves by hundredths,
        // but selects its line-height rule from the original float.
        val density = resources.displayMetrics.density.toRawBits()
        val scale = resources.configuration.fontScale.toRawBits()
        val size = sizeSp.toRawBits()
        val line = lineSp.toRawBits()
        for (entry in entries) {
            if (entry != null && entry.density == density && entry.fontScale == scale &&
                entry.size == size && entry.line == line) return entry.metrics
        }

        val metrics = NativeTypographyMetrics(sizeSp, lineSp, 400).resolveEditorMetrics(Density(context))
        val current = context.resources
        if (current.displayMetrics.density.toRawBits() == density && current.configuration.fontScale.toRawBits() == scale) {
            entries[next] = Entry(density, scale, size, line, metrics)
            next = (next + 1) % entries.size
        }
        return metrics
    }
}
