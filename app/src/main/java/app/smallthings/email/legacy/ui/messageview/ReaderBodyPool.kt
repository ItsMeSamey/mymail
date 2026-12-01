package app.smallthings.email.legacy.ui.messageview

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.MutableContextWrapper
import android.view.View
import android.view.ViewGroup
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.legacy.view.NativeMessageBodyView
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/** An activity owns at most one spare renderer. Visible pager pages always have exclusive views. */
class ReaderBodyPool(private val activity: Activity) : AutoCloseable {
    interface Owner {
        val readerBodyPool: ReaderBodyPool
    }

    private var spare: NativeMessageBodyView? = null
    private val checkedOut = Collections.newSetFromMap(WeakHashMap<NativeMessageBodyView, Boolean>())
    private var prediction: WeakReference<NativeMessageBodyView>? = null
    internal var pressedDocument: PressedReaderDocument? = null
    internal var pressEpoch = 0L
        private set
    private var ready = false
    private var closed = false
    private var acceptReturns = true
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

    fun warm() {
        if (closed || spare != null || activity.isDestroyed) return
        acceptReturns = true
        ReaderOpenQaTrace.markContext("spare-warm-start")
        spare = newView(activity)
        ready = true
        ReaderOpenQaTrace.markContext("spare-warm-dispatched")
    }

    internal fun acquire(context: Context): NativeMessageBodyView {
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
    internal fun acquireReady(context: Context): NativeMessageBodyView? {
        if (!hasReady) return null
        return takeReadySpare(context)?.apply {
            prediction = WeakReference(this)
            visibility = View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
    }

    /** The selecting page has separately verified message, source and policy before this transfer. */
    internal fun adoptReady(context: Context, renderer: NativeMessageBodyView): NativeMessageBodyView? =
        adoptReady(context, renderer, 0, null)

    internal fun adoptReady(
        context: Context, renderer: NativeMessageBodyView, stagedWidth: Int, selectedPlain: (() -> Boolean)?,
    ): NativeMessageBodyView? {
        return adoptPressed(context, renderer, stagedWidth, selectedPlain, null)
    }

    internal fun adoptPressed(
        context: Context, renderer: NativeMessageBodyView, stagedWidth: Int, selectedPlain: (() -> Boolean)?,
        finalParent: MessageContainerView?,
    ): NativeMessageBodyView? {
        if (prediction?.get() !== renderer || renderer.parent !== finalParent ||
            !acceptReturns || closed || activity.isFinishing || activity.isDestroyed || from(context) !== this
        ) return null
        prediction = null
        renderer.retire()
        renderer.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        (renderer.context as MutableContextWrapper).baseContext = context
        return renderer
    }

    private fun takeReadySpare(context: Context): NativeMessageBodyView? {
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

    private fun newView(context: Context) = NativeMessageBodyView(MutableContextWrapper(context))

    internal fun release(view: NativeMessageBodyView) {
        if (!checkedOut.remove(view)) return
        if (prediction?.get() === view) prediction = null
        view.retire()
        (view.parent as? ViewGroup)?.removeView(view)
        if (!acceptReturns || closed || spare != null || activity.isFinishing || activity.isDestroyed) return
        (view.context as MutableContextWrapper).baseContext = activity
        view.id = View.NO_ID
        spare = view
        ready = true
    }

    fun trim() {
        pressEpoch++
        acceptReturns = false
        prediction = null
        pressedDocument?.close()
        spare?.retire()
        spare = null
        ready = false
    }

    override fun close() {
        closed = true
        trim()
    }

    internal companion object {
        fun from(context: Context): ReaderBodyPool? {
            var current = context
            while (current is ContextWrapper) {
                if (current is Owner) return current.readerBodyPool
                val base = current.baseContext
                if (base === current) break
                current = base
            }
            return null
        }
    }
}
