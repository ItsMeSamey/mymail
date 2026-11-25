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
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.legacy.view.MessageWebView
import java.io.ByteArrayInputStream

/** An activity owns at most one spare renderer. Visible pager pages always have exclusive views. */
class ReaderWebViewPool(private val activity: Activity) : AutoCloseable {
    interface Owner {
        val readerWebViewPool: ReaderWebViewPool
    }

    private var spare: MessageWebView? = null
    private var ready = false
    private var closed = false
    private var acceptReturns = true
    private var generation = 0L
    private var timeout: Runnable? = null

    fun warm() {
        if (closed || spare != null || activity.isDestroyed) return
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
        val idle = spare
        if (closed || !ready || idle == null) {
            ReaderOpenQaTrace.markContext("renderer-new-start")
            return newView(context).also { ReaderOpenQaTrace.markContext("renderer-new-ready") }
        }
        ReaderOpenQaTrace.markContext("renderer-acquired-spare")
        spare = null
        ready = false
        (idle.parent as? ViewGroup)?.removeView(idle)
        (idle.context as MutableContextWrapper).baseContext = context
        return idle
    }

    private fun newView(context: Context) = MessageWebView(MutableContextWrapper(context))

    internal fun release(view: MessageWebView) {
        view.retireReaderDocument()
        if (!acceptReturns || closed || spare != null || activity.isFinishing || activity.isDestroyed) {
            view.destroy()
            return
        }
        (view.context as MutableContextWrapper).baseContext = activity
        val decor = activity.window.decorView as? ViewGroup
        if (decor == null || !decor.isAttachedToWindow) {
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
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(byteArrayOf()))

            override fun onPageCommitVisible(web: WebView, url: String) = complete(url)

        }
        view.id = View.NO_ID
        view.visibility = View.INVISIBLE
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        decor.addView(view, FrameLayout.LayoutParams(1, 1))
        timeout = Runnable { if (spare === view && generation == ticket && !ready) trim() }
        view.postDelayed(checkNotNull(timeout), 3000L)
        view.loadUrl(blank)
    }

    fun trim() {
        acceptReturns = false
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
