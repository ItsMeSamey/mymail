package app.smallthings.email.legacy.view

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import app.smallthings.email.compat.html.cleaner.ReaderHtmlCache
import app.smallthings.email.core.ui.theme.api.nativeReaderPalette
import java.lang.ref.WeakReference
import kotlinx.coroutines.Dispatchers
import org.smallthingz.blitz.EmailHtmlView.LayoutWire
import kotlinx.coroutines.asExecutor

/** A bounded worker for a confirmed local foreground selection. */
internal object ConfirmedForegroundWire {
    private val flight = ConfirmedWireFlight<LayoutWire>()
    private val cache get() = ReaderHtmlCache.shared
    private class Candidate(
        val ticket: ConfirmedWireFlight.Ticket<LayoutWire>,
        val owner: ReaderHtmlCache.ProjectionOwner, val projection: NativeReaderProjection,
        val width: Int, val height: Int, val density: Float, val scale: Float, val window: WeakReference<Any>,
        val epoch: Long, val generation: Long, val until: Long,
    ) {
        fun current() = SystemClock.uptimeMillis() < until && epoch == cache.currentWireEpoch() &&
            generation == cache.currentGeneration() && cache.ownsSelectedSource(owner, projection.source)
    }
    private val offered = java.util.concurrent.atomic.AtomicReference<Candidate?>()

    init { cache.onProjectionInvalidated = ::retire }

    fun retire() { offered.set(null); flight.retire() }

    fun capture(v: View, owner: ReaderHtmlCache.ProjectionOwner, html: String,
                generation: Long, dark: Boolean, original: Boolean,
                executor: java.util.concurrent.Executor = Dispatchers.Default.asExecutor()) {
        val token = v.windowToken ?: return
        if (!v.isAttachedToWindow || !v.hasWindowFocus() || v.width <= 0 ||
            html.length !in ReaderHtmlCache.SELECTED_PROJECTION_MIN..ReaderHtmlCache.SELECTED_PROJECTION_MAX ||
            !cache.ownsSelectedSource(owner, html)) return
        val ticket = flight.reserve() ?: return
        val p = NativeReaderProjection.capture(v.context, html, v.context.nativeReaderPalette(), dark, original)
        val m = v.resources.displayMetrics
        val c = Candidate(ticket, owner, p, v.width, m.heightPixels, m.density, v.resources.configuration.fontScale,
            WeakReference<Any>(token), cache.currentWireEpoch(), generation, SystemClock.uptimeMillis()+3500)
        // A clear or account removal cannot race the validity check and re-publish an expired owner.
        synchronized(cache) {
            if (!c.current() || !flight.live(ticket)) { flight.retire(ticket); return }
            offered.set(c)
        }
        val ref = WeakReference(ticket)
        Handler(Looper.getMainLooper()).postDelayed({
            ref.get()?.let { expired ->
                offered.get()?.takeIf { it.ticket === expired }?.let { offered.compareAndSet(it, null) }
                flight.retire(expired)
            }
        }, 3500)
        executor.execute {
            try {
                if (!flight.live(ticket) || !c.current()) { flight.retire(ticket); return@execute }
                val projected = p.confirmedReadOnly(owner)
                if (projected.length > ReaderHtmlCache.SELECTED_PROJECTION_OUTPUT_MAX || !flight.live(ticket) || !c.current()) {
                    flight.retire(ticket)
                    return@execute
                }
                if (p.previousWire(c.epoch,owner) != null || p.hasStoredWire()) {
                    flight.retire(ticket)
                    return@execute
                }
                flight.startWorker(ticket, projected, { wire ->
                    wire.retainedBytes() <= LayoutWire.MAX_RETAINED_BYTES
                }) {
                    LayoutWire.prepare(projected,c.width,c.height,c.density,p.dark)
                }
            } catch (_: Exception) {
                flight.retire(ticket)
            } catch (_: LinkageError) {
                flight.retire(ticket)
            } finally {
                if (!flight.live(ticket)) offered.compareAndSet(c, null)
            }
        }
    }

    /** Called on main only after native producer captured an attached guarded request. */
    fun bind(v: View, selected: NativeReaderProjection, owner: ReaderHtmlCache.ProjectionOwner):
        ((Int,Int,Float,Boolean,String)->LayoutWire?)? {
        val c = offered.getAndSet(null) ?: return null
        if (c.owner != owner || c.projection.source !== selected.source || c.window.get() !== v.windowToken ||
            !v.isAttachedToWindow ||
            c.projection.colors != selected.colors || c.projection.originalColors != selected.originalColors ||
            c.projection.dark != selected.dark || !c.current()) {
            flight.retire(c.ticket)
            return null
        }
        val actualScale = v.resources.configuration.fontScale
        return { width,height,density,dark,projected ->
            if (!ConfirmedWireFlight.matchesViewport(c.width,c.height,c.density,c.scale,selected.dark,
                    width,height,density,actualScale,dark) || !c.current()) {
                flight.retire(c.ticket)
                null
            } else {
                flight.claimWorker(c.ticket,projected)?.takeIf { c.current() }
            }
        }
    }
}
