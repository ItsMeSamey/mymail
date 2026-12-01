package app.smallthings.email.core.android.common.view

import android.view.View
import androidx.annotation.MainThread

typealias ReaderQaObserver = (Any?, String, View?, (() -> Boolean)?, Long) -> Unit

/** The isolated instrumentation owns installation and the synchronous click's selection token. */
object ReaderOpenQaTrace {
    private var observer: ReaderQaObserver? = null
    internal val isObserved: Boolean get() = observer != null
    private var pendingSelection: Trace? = null

    class Trace internal constructor(
        private val selection: Any?,
        private val observer: ReaderQaObserver,
    ) {
        fun mark(phase: String) = markAt(phase, System.nanoTime())

        internal fun markAt(phase: String, nanos: Long) = observer(selection, phase, null, null, nanos)

        @MainThread
        fun markFrame(phase: String, renderer: View, ownsVisibleDocument: () -> Boolean) =
            observer(selection, phase, renderer, ownsVisibleDocument, System.nanoTime())
    }

    @MainThread
    fun observeForQa(observer: ReaderQaObserver?) {
        this.observer = observer
        pendingSelection = null
    }

    @MainThread
    fun setSelectionForQa(selection: Any?) {
        pendingSelection = if (selection == null) null else observer?.let { Trace(selection, it) }
    }

    @MainThread
    fun takeSelection(): Trace? = pendingSelection.also { pendingSelection = null }

    /** Context work can outlive the initiating callback. Keep its original observer. */
    @MainThread
    fun contextTrace(): Trace? = observer?.let { Trace(null, it) }

    @MainThread
    fun markContext(phase: String) {
        observer?.invoke(null, phase, null, null, System.nanoTime())
    }
}
