package app.smallthings.email.legacy.ui.messageview

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.MutableContextWrapper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.android.R
import app.smallthings.email.legacy.view.MessageWebView
import java.io.ByteArrayInputStream
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/** An activity owns at most one spare renderer. Visible pager pages always have exclusive views. */
class ReaderWebViewPool(private val activity: Activity) : AutoCloseable {
    interface Owner {
        val readerWebViewPool: ReaderWebViewPool
    }

    private var spare: MessageWebView? = null
    private val checkedOut = Collections.newSetFromMap(WeakHashMap<MessageWebView, Boolean>())
    private var prediction: WeakReference<MessageWebView>? = null
    internal var pressedDocument: PressedReaderDocument? = null
    internal var pressEpoch = 0L
        private set
    private var ready = false
    private var closed = false
    private var acceptReturns = true
    private var generation = 0L
    private var timeout: Runnable? = null
    private var onResetReady: (() -> Unit)? = null

    internal val hasPendingReset: Boolean
        get() = !closed && acceptReturns && timeout != null && spare != null && !ready

    /** One held gesture can retry after the already-issued neutral navigation. Never allocates a renderer. */
    internal fun afterPendingReset(callback: () -> Unit): (() -> Unit)? {
        if (!hasPendingReset || onResetReady != null) return null
        onResetReady = callback
        return { if (onResetReady === callback) onResetReady = null }
    }

    // Reader-idle provisioning can add only a second renderer beside the sole selected lease.
    internal val canWarmForSwipe: Boolean
        get() = !closed && acceptReturns && spare == null && checkedOut.size == 1 && prediction?.get() == null &&
            !activity.isFinishing && !activity.isDestroyed

    internal fun warmForSwipe() {
        if (!canWarmForSwipe) return
        ReaderOpenQaTrace.markContext("reader-idle-spare-start")
        warm()
        ReaderOpenQaTrace.markContext("reader-idle-spare-dispatched")
    }

    private fun mayKeepSpare(): Boolean =
        activity !is LifecycleOwner || activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    fun warm() {
        if (closed || spare != null || activity.isDestroyed || !mayKeepSpare()) return
        acceptReturns = true
        // Start Chromium's first local document while the list is idle. This pristine view may
        // be checked out immediately: no message has ever been bound to it.
        ReaderOpenQaTrace.markContext("spare-warm-start")
        spare = newView(activity).apply {
            setReaderNetworkAllowed(false)
            loadUrl("data:text/html,%3C!--reader-warm--%3E")
        }
        ready = true
        ReaderOpenQaTrace.markContext("spare-warm-dispatched")
    }

    internal fun acquire(context: Context): MessageWebView {
        acceptReturns = !closed
        takeReadySpare(context)?.let { return it }
        ReaderOpenQaTrace.markContext("renderer-new-start")
        return newView(context).also {
            checkedOut.add(it)
            ReaderOpenQaTrace.markContext("renderer-new-ready")
        }
    }

    internal val hasReady: Boolean
        get() = !closed && acceptReturns && ready && spare != null && prediction?.get() == null &&
            !activity.isFinishing && !activity.isDestroyed

    /** Exclusive, detached lease for prediction. Detach before release, just like a visible page. */
    internal fun acquireReady(context: Context): MessageWebView? {
        if (!hasReady) return null
        return takeReadySpare(context)?.apply {
            prediction = WeakReference(this)
            visibility = View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
    }

    /** The selecting page has separately verified message, source and policy before this transfer. */
    internal fun adoptReady(context: Context, renderer: MessageWebView): MessageWebView? =
        adoptReady(context, renderer, 0, null)

    internal fun adoptReady(
        context: Context, renderer: MessageWebView, stagedWidth: Int, selectedPlain: (() -> Boolean)?,
    ): MessageWebView? {
        return adoptPressed(context, renderer, stagedWidth, selectedPlain, null)
    }

    internal fun adoptPressed(
        context: Context, renderer: MessageWebView, stagedWidth: Int, selectedPlain: (() -> Boolean)?,
        finalParent: MessageContainerView?,
    ): MessageWebView? {
        if (prediction?.get() !== renderer || renderer.parent !== finalParent ||
            !acceptReturns || closed || activity.isFinishing || activity.isDestroyed || from(context) !== this
        ) return null
        prediction = null
        if (selectedPlain == null || !renderer.reserveCommittedPlain(stagedWidth, selectedPlain)) renderer.retireReaderDocument()
        renderer.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        (renderer.context as MutableContextWrapper).baseContext = context
        return renderer
    }

    private fun takeReadySpare(context: Context): MessageWebView? {
        if (closed || !ready) return null
        val idle = spare ?: return null
        ReaderOpenQaTrace.markContext("renderer-acquired-spare")
        spare = null
        ready = false
        (idle.parent as? ViewGroup)?.removeView(idle)
        (idle.context as MutableContextWrapper).baseContext = context
        checkedOut.add(idle)
        return idle
    }

    private fun newView(context: Context) = MessageWebView(MutableContextWrapper(context))

    internal fun release(view: MessageWebView) {
        checkedOut.remove(view)
        if (prediction?.get() === view) prediction = null
        view.retireReaderDocument()
        if (!acceptReturns || closed || spare != null || activity.isFinishing || activity.isDestroyed || !mayKeepSpare()) {
            view.destroy()
            return
        }
        (view.context as MutableContextWrapper).baseContext = activity
        val resetHost = activity.findViewById<FrameLayout>(R.id.reader_reset_host)
        if (resetHost == null || !resetHost.isAttachedToWindow) {
            view.destroy()
            return
        }
        spare = view
        ready = false
        val ticket = ++generation
        val trace = ReaderOpenQaTrace.contextTrace()
        // A data: navigation replaces the DOM. An about:blank fragment could only scroll the previous page.
        val blank = "data:text/html,%3C!--email-reset-$ticket--%3E"
        fun complete(url: String?) {
            if (spare !== view || generation != ticket || ready || url != blank) return
            view.clearHistory()
            view.clearMatches()
            view.scrollTo(0, 0)
            timeout?.let(view::removeCallbacks)
            timeout = null
            (view.parent as? ViewGroup)?.removeView(view)
            view.webViewClient = WebViewClient()
            ready = true
            trace?.mark("spare-reset-committed")
            val notify = onResetReady
            onResetReady = null
            notify?.invoke()
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(byteArrayOf()))

            override fun onPageCommitVisible(web: WebView, url: String) = complete(url)

        }
        view.id = View.NO_ID
        view.visibility = View.INVISIBLE
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        resetHost.addView(view, FrameLayout.LayoutParams(1, 1))
        timeout = Runnable { if (spare === view && generation == ticket && !ready) trim() }
        view.postDelayed(checkNotNull(timeout), 3000L)
        view.loadUrl(blank)
    }

    fun trim() {
        onResetReady = null
        pressEpoch++
        acceptReturns = false
        prediction = null
        pressedDocument?.close()
        val view = spare ?: return
        spare = null
        ready = false
        generation++
        timeout?.let(view::removeCallbacks)
        timeout = null
        (view.parent as? ViewGroup)?.removeView(view)
        view.stopLoading()
        view.destroy()
    }

    override fun close() {
        closed = true
        trim()
    }

    internal companion object {
        fun from(context: Context): ReaderWebViewPool? {
            var current = context
            while (current is ContextWrapper) {
                if (current is Owner) return current.readerWebViewPool
                val base = current.baseContext
                if (base === current) break
                current = base
            }
            return null
        }
    }
}
