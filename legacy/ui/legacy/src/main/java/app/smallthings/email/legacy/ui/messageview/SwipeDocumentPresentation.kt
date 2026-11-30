package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory.NeighborDocument
import kotlinx.coroutines.CancellationException
import android.os.IBinder
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.view.MessageWebView
import app.smallthings.email.legacy.view.PassiveReaderProjection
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
    private val pool: ReaderWebViewPool,
    private val renderer: MessageWebView,
    private val slot: FrameLayout,
) {
    private var released = false
    private var nativeFeedbackShown = false

    private var stopViewportWatch: (() -> Unit)? = null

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
        stopWatchingViewport()
        nativeFeedbackShown = true
        renderer.visibility = View.INVISIBLE
    }

    private data class FencedLayout(val window: IBinder, val attachmentCount: Int, val width: Int)
    private var stagedUrl: String? = null
    private var fencedLayout: FencedLayout? = null
    private var pendingReveal: (() -> Unit)? = null

    fun revealAfterFreshFence(current: () -> Boolean, deferred: () -> Unit) {
        if (released) return
        if (!current()) {
            deferred()
            return
        }
        val url = stagedUrl ?: run {
            pendingReveal = { revealAfterFreshFence(current, deferred) }
            return
        }
        renderer.postVisualStateCallback(2, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                if (!released && !nativeFeedbackShown && current() && renderer.parent === slot &&
                    renderer.committedReaderDocumentUrl == url) {
                    fencedLayout = currentFencedLayout()
                    slot.findViewById<View>(R.id.reader_pending_body_cover).visibility = View.INVISIBLE
                    renderer.visibility = View.VISIBLE
                } else if (!released && !nativeFeedbackShown) deferred()
            }
        })
    }

    fun bind(document: String, config: WebViewConfigProvider, height: Int, current: () -> Boolean) =
        bindDocument(document, config, height, current, null)

    fun bindHeld(document: String, config: WebViewConfigProvider, height: Int, current: () -> Boolean,
        ready: () -> Boolean, changed: () -> Unit, projection: PassiveReaderProjection? = null,
    ) = bindDocument(document, config, height, current, null, ready, changed, projection)

    fun bindPredicted(document: String, config: WebViewConfigProvider, height: Int, current: () -> Boolean,
        projection: PassiveReaderProjection? = null, fenced: () -> Unit,
    ) = bindDocument(document, config, height, current, fenced, projection = projection)

    private fun bindDocument(document: String, config: WebViewConfigProvider, height: Int, current: () -> Boolean, fenced: (() -> Unit)?,
        ready: (() -> Boolean)? = null, changed: (() -> Unit)? = null, projection: PassiveReaderProjection? = null,
    ) {
        renderer.visibility = View.INVISIBLE
        renderer.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        renderer.configure(config.createForMessageView())
        renderer.setReaderNetworkAllowed(false)
        renderer.isFocusable = false
        renderer.isLongClickable = false
        renderer.setOnTouchListener { _, _ -> true }
        slot.addView(renderer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, height))
        renderer.displayPassiveReaderDocument(document, allowSwipePlainPromotion = true, projection = projection) committed@{
            if (released || !current()) return@committed
            val url = renderer.committedReaderDocumentUrl ?: return@committed
            renderer.postVisualStateCallback(1, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (requestId == 1L && !released && !nativeFeedbackShown && current() &&
                        renderer.committedReaderDocumentUrl == url
                    ) {
                        stagedUrl = url
                        if (ready != null && !ready()) {
                            fencedLayout = null
                            changed?.invoke()
                        } else {
                            fencedLayout = currentFencedLayout()
                            if (fenced == null) {
                                slot.findViewById<View>(R.id.reader_pending_body_cover).visibility = View.INVISIBLE
                                renderer.visibility = View.VISIBLE
                            } else {
                                fenced()
                                val reveal = pendingReveal
                                pendingReveal = null
                                reveal?.invoke()
                            }
                        }
                    }
                }
            })
        }
    }

    private fun currentFencedLayout(): FencedLayout? {
        val window = renderer.windowToken ?: return null
        if (renderer.parent !== slot || !renderer.isAttachedToWindow || !renderer.isLaidOut ||
            renderer.isLayoutRequested || slot.isLayoutRequested || renderer.width <= 0 || renderer.height <= 0
        ) return null
        return FencedLayout(window, renderer.readerWindowAttachmentCount, renderer.width)
    }

    fun fencedWidth(window: IBinder?): Int {
        val layout = fencedLayout ?: return 0
        if (released || window !== layout.window || stagedUrl == null || renderer.committedReaderDocumentUrl != stagedUrl ||
            currentFencedLayout() != layout
        ) return 0
        return layout.width
    }

    fun takeForSelected(target: ReaderWebViewPool): MessageWebView? {
        if (target !== pool) return null
        return detach()
    }

    private fun detach(): MessageWebView {
        check(!released)
        released = true
        stopWatchingViewport()
        if (renderer.parent === slot) slot.removeView(renderer)
        renderer.setOnTouchListener(null)
        renderer.isFocusable = true
        renderer.isLongClickable = true
        renderer.visibility = View.INVISIBLE
        return renderer
    }

    fun release() {
        if (!released) pool.release(detach())
    }
}
