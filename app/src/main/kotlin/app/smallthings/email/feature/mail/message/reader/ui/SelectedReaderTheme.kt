package app.smallthings.email.legacy.ui.messageview

import android.content.Context
import android.os.IBinder
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.compat.legacy.message.controller.MessageReference
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import app.smallthings.email.core.ui.theme.api.nativeThemeIsDark
import app.smallthings.email.legacy.mailstore.MessageViewInfo
import app.smallthings.email.legacy.view.NativeReaderProjection
import org.smallthingz.ui.NativeReaderPalette

/** One actual selection. Pure color projection can overlap page setup after the envelope is published. */
internal class SelectedReaderTheme(
    val reference: MessageReference,
    private val generation: Long,
    private val trace: ReaderOpenQaTrace.Trace?,
) {
    private class Appearance(
        val window: IBinder,
        val colors: NativeReaderPalette,
        val dark: Boolean,
        val quote: String,
        val original: Boolean,
    )
    @Volatile private var appearance: Appearance? = null
    private var prepared: Pair<MessageViewInfo, NativeReaderProjection>? = null

    fun capture(context: Context, window: IBinder, original: Boolean) {
        val quote = "--${context.packageName.replace('.', '-')}__blockquote-default-border-color"
        appearance = Appearance(window, context.nativeReaderPalette(), context.nativeThemeIsDark(), quote, original)
    }

    fun matches(window: IBinder, projection: NativeReaderProjection): Boolean = appearance?.let {
        it.window === window && it.colors == projection.colors && it.dark == projection.dark && it.original == projection.originalColors
    } == true && generation == ReaderHtmlCache.shared.currentGeneration()

    fun prepare(info: MessageViewInfo) {
        val settings = appearance ?: return
        val source = info.text ?: return
        if (source.length > 16_384 || generation != ReaderHtmlCache.shared.currentGeneration()) return
        val projection = NativeReaderProjection(source, settings.colors, settings.dark, settings.quote, settings.original)
        // Only immutable sanitized text is used after the message itself has been delivered.
        val length = try {
            projection.layoutSource().length
        } catch (_: RuntimeException) {
            return
        } catch (_: LinkageError) {
            return
        }
        synchronized(this) {
            if (length <= 48 * 1024 && appearance === settings && generation == ReaderHtmlCache.shared.currentGeneration()) {
                prepared = info to projection
                trace?.mark("selected-theme-prepared")
            }
        }
    }

    @Synchronized fun take(info: MessageViewInfo, window: IBinder?): NativeReaderProjection? {
        val result = prepared
        val accepted = result?.takeIf { it.first === info && window != null && appearance?.window === window &&
            generation == ReaderHtmlCache.shared.currentGeneration() }?.second
        close()
        if (accepted != null) trace?.mark("selected-theme-offered")
        return accepted
    }

    @Synchronized fun close() {
        appearance = null
        prepared = null
    }
}
