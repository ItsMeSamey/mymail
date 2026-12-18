package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory.NeighborDocument
import kotlinx.coroutines.CancellationException
import android.view.View
import android.widget.FrameLayout
import app.smallthings.email.android.R
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.view.NativeReaderProjection
import app.smallthings.email.legacy.view.NativeMessageBodyView
import app.smallthings.email.legacy.view.WebViewConfigProvider

/** The fragment retires this request when its gesture target, row, generation, or view changes. */
internal class SwipeDocumentRequest(private val row: MessageListItem, private val generation: Long) {
    var declined = false
        private set

    fun matches(row: MessageListItem, generation: Long): Boolean = this.row === row && this.generation == generation

    fun onFailureIfCurrent(isCurrent: Boolean, prepareFallback: () -> Unit) {
        if (!isCurrent || declined) return
        declined = true
        prepareFallback()
    }
}

/** The gesture can become a selected read while bounded local MIME is being decoded. */
internal suspend fun loadCurrentSwipeDocument(
    isCurrent: () -> Boolean,
    load: suspend () -> NeighborDocument?,
): NeighborDocument? {
    if (!isCurrent()) return null
    val document = try {
        load()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    return document?.takeIf { isCurrent() }
}

/** An inert offline document, exposed after its matching commit and visual fence. */
internal class SwipeDocumentPresentation(
    private val pool: ReaderBodyPool,
    private val renderer: NativeMessageBodyView,
    private val slot: FrameLayout,
    private val originalColors: Boolean = false,
    private val projection: NativeReaderProjection? = null,
) {
    private var released = false
    private var nativeFeedbackShown = false

    private var stopViewportWatch: (() -> Unit)? = null

    fun hasRevealedFrame(): Boolean = !released && !nativeFeedbackShown && renderer.parent === slot &&
        renderer.visibility == View.VISIBLE && stagedTicket != null && renderer.committedPreview == stagedTicket

    fun stopWatchingViewport() {
        stopViewportWatch?.invoke()
        stopViewportWatch = null
    }

    fun watchRevealedViewport(viewport: View, bounds: android.graphics.Rect, changed: () -> Unit) {
        stopWatchingViewport()
        lateinit var unregister: () -> Unit
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (stopViewportWatch === unregister && !released && !nativeFeedbackShown &&
                renderer.parent === slot && renderer.visibility == View.VISIBLE &&
                (slot.left != bounds.left || slot.top != bounds.top || slot.right != bounds.right || viewport.height != bounds.bottom)) {
                stopWatchingViewport()
                renderer.visibility = View.INVISIBLE
                slot.findViewById<View>(R.id.reader_pending_body_cover).visibility = View.VISIBLE
                changed()
            }
        }
        slot.addOnLayoutChangeListener(listener)
        viewport.addOnLayoutChangeListener(listener)
        unregister = {
            slot.removeOnLayoutChangeListener(listener)
            viewport.removeOnLayoutChangeListener(listener)
        }
        stopViewportWatch = unregister
    }

    fun hideUntilSelected() {
        if (released) return
        stopWatchingViewport()
        pendingReveal = null
        nativeFeedbackShown = true
        renderer.visibility = View.INVISIBLE
    }

    private var stagedTicket: Long? = null
    private var pendingReveal: (() -> Unit)? = null
    private enum class Event { Predicted, Held, Claim, Fresh }
    private enum class Effect { Ignore, Stage, Queue, Fence, Reveal, Recover }

    private fun step(event: Event, owned: Boolean, ticket: Boolean, ready: Boolean = true) =
        if (released || nativeFeedbackShown) Effect.Ignore
        else Effect.entries[ReaderPresentation.preview(event.ordinal, owned, ticket, ready)]

    fun revealAfterFreshFence(current: () -> Boolean, deferred: () -> Unit) {
        if (released || nativeFeedbackShown) return
        val ticket = stagedTicket
        when (step(Event.Claim, current(), ticket != null)) {
            Effect.Queue -> pendingReveal = { revealAfterFreshFence(current, deferred) }
            Effect.Fence -> fence(Event.Fresh, checkNotNull(ticket), current, null, deferred)
            Effect.Recover -> deferred()
            else -> Unit
        }
    }

    private fun fence(event: Event, ticket: Long, current: () -> Boolean, ready: (() -> Boolean)?, changed: (() -> Unit)?) {
        renderer.afterPreviewLayout {
            if (released || nativeFeedbackShown) return@afterPreviewLayout
            val owned = renderer.parent === slot && current()
            val matches = renderer.committedPreview == ticket
            when (step(event, owned, matches, owned && matches && ready?.invoke() != false)) {
                Effect.Stage -> {
                    stagedTicket = ticket
                    val reveal = pendingReveal
                    pendingReveal = null
                    reveal?.invoke()
                }
                Effect.Reveal -> {
                    stagedTicket = ticket
                    slot.findViewById<View>(R.id.reader_pending_body_cover).visibility = View.INVISIBLE
                    renderer.visibility = View.VISIBLE
                }
                Effect.Recover -> {
                    if (event == Event.Held) stagedTicket = ticket
                    changed?.invoke()
                }
                else -> Unit
            }
        }
    }

    fun bind(document: String, config: WebViewConfigProvider, height: Int, current: () -> Boolean) {
        if (!bindPreview(document, config, height, current, { true }, {})) release()
    }

    fun bindPreview(document: String, config: WebViewConfigProvider, height: Int, current: () -> Boolean,
        ready: (() -> Boolean)? = null, changed: (() -> Unit)? = null,
    ): Boolean {
        fun active() = !released && !nativeFeedbackShown && current() && !released && !nativeFeedbackShown
        if (released || nativeFeedbackShown) return false
        renderer.visibility = View.INVISIBLE
        renderer.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        val settings = config.current()
        if (released || nativeFeedbackShown) return false
        renderer.configure(settings, originalColors)
        if (released || nativeFeedbackShown) return false
        renderer.isFocusable = false
        renderer.isLongClickable = false
        if (!active()) return false
        slot.addView(renderer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, height))
        // addView can synchronously cancel this preview and even reassign its renderer.
        if (!active() || renderer.parent !== slot) return false
        renderer.displayPreparedPreview(document, projection) {
            if (!released && !nativeFeedbackShown && current()) renderer.committedPreview?.let { ticket ->
                fence(if (ready == null) Event.Predicted else Event.Held, ticket, current, ready, changed)
            }
        }
        return active() && renderer.parent === slot
    }

    fun takeForSelected(target: ReaderBodyPool): NativeMessageBodyView? {
        if (target !== pool || released) return null
        released = true
        pendingReveal = null
        stopWatchingViewport()
        if (renderer.parent === slot) slot.removeView(renderer)
        renderer.setOnTouchListener(null)
        renderer.isFocusable = true
        renderer.isLongClickable = true
        renderer.visibility = View.INVISIBLE
        return renderer
    }

    fun release() {
        takeForSelected(pool)?.let(pool::release)
    }
}
