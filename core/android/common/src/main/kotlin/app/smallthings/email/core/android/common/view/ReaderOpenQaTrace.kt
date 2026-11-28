package app.smallthings.email.core.android.common.view

import android.webkit.WebView
import androidx.annotation.MainThread

typealias ReaderQaObserver = (Any?, String, WebView?, (() -> Boolean)?, Long) -> Unit

/** The isolated instrumentation owns installation and the synchronous click's selection token. */
object ReaderOpenQaTrace {
    private var observer: ReaderQaObserver? = null
    private var passiveDocumentReceipts = false
    private var pendingSelection: Trace? = null

    class Trace internal constructor(
        private val selection: Any?,
        val includesPassiveDocumentReceipts: Boolean = false,
        private val observer: ReaderQaObserver,
    ) {
        fun mark(phase: String) = markAt(phase, System.nanoTime())

        internal fun markAt(phase: String, nanos: Long) = observer(selection, phase, null, null, nanos)

        @MainThread
        fun markWebView(phase: String, web: WebView) = markWebView(phase, web, System.nanoTime())

        @MainThread
        fun markWebView(phase: String, web: WebView, observedAtNanos: Long) =
            observer(selection, phase, web, null, observedAtNanos)

        @MainThread
        fun documentFence(web: WebView, isCurrentDocument: () -> Boolean) =
            observer(selection, "production-visual-fence", web, isCurrentDocument, System.nanoTime())
    }

    @MainThread
    fun observeForQa(observer: ReaderQaObserver?) = observeForQa(false, observer)

    @MainThread
    fun observeForQa(includePassiveDocumentReceipts: Boolean, observer: ReaderQaObserver?) {
        this.observer = observer
        passiveDocumentReceipts = observer != null && includePassiveDocumentReceipts
        pendingSelection = null
    }

    @MainThread
    fun setSelectionForQa(selection: Any?) {
        pendingSelection = if (selection == null) null else observer?.let { Trace(selection, passiveDocumentReceipts, it) }
    }

    @MainThread
    fun takeSelection(): Trace? = pendingSelection.also { pendingSelection = null }

    /** Context work can outlive the initiating callback. Keep its original observer. */
    @MainThread
    fun contextTrace(): Trace? = observer?.let { Trace(null, passiveDocumentReceipts, it) }

    @MainThread
    fun markContext(phase: String) {
        observer?.invoke(null, phase, null, null, System.nanoTime())
    }
}
