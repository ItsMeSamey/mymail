package app.smallthings.email.legacy.ui.messageview

import app.smallthings.email.legacy.activity.MessageLoaderHelperFactory.NeighborDocument
import kotlinx.coroutines.CancellationException
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import app.smallthings.email.legacy.ui.R
import app.smallthings.email.legacy.ui.messagelist.MessageListItem
import app.smallthings.email.legacy.view.MessageWebView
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

    fun hideUntilSelected() {
        nativeFeedbackShown = true
        renderer.visibility = View.INVISIBLE
    }

    fun bind(document: String, config: WebViewConfigProvider, height: Int, current: () -> Boolean) {
        renderer.visibility = View.INVISIBLE
        renderer.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        renderer.configure(config.createForMessageView())
        renderer.setReaderNetworkAllowed(false)
        renderer.isFocusable = false
        renderer.isLongClickable = false
        renderer.setOnTouchListener { _, _ -> true }
        slot.addView(renderer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, height))
        renderer.displayPassiveReaderDocument(document) committed@{
            if (released || !current()) return@committed
            renderer.postVisualStateCallback(1, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (!released && !nativeFeedbackShown && current() && renderer.committedReaderDocumentUrl != null) {
                        slot.findViewById<View>(R.id.reader_pending_excerpt).visibility = View.INVISIBLE
                        renderer.visibility = View.VISIBLE
                    }
                }
            })
        }
    }

    fun takeForSelected(target: ReaderWebViewPool): MessageWebView? {
        if (target !== pool) return null
        return detach()
    }

    private fun detach(): MessageWebView {
        check(!released)
        released = true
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
