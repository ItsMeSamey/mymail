package app.smallthings.email.legacy.ui.messageview

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.MutableContextWrapper
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import app.smallthings.email.core.android.common.view.ReaderOpenQaTrace
import app.smallthings.email.legacy.view.NativeMessageBodyView
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** An activity owns at most one spare renderer. Visible pager pages always have exclusive views. */
class ReaderBodyPool(private val activity: Activity) : AutoCloseable {
    interface Owner {
        val readerBodyPool: ReaderBodyPool
    }

    private var spare: NativeMessageBodyView? = null
    // One weak registry for both ownership and the generation of each lease.
    private val loans = WeakHashMap<NativeMessageBodyView, Long>()
    private val checkedOut = loans.keys
    private var prediction: WeakReference<NativeMessageBodyView>? = null
    internal var pressedDocument: PressedReaderDocument? = null
    internal var pressEpoch = 0L
        private set
    private var closed = false
    private var provisioning = false
    private var acceptReturns = true

    private fun allows(mask: Int, localUnits: Int = -1) = ReaderPagerWire.leases(
        closed, acceptReturns, spare != null, checkedOut.size, prediction?.get() != null,
        activity.isFinishing, activity.isDestroyed, localUnits,
    ) and mask != 0

    internal val hasReady get() = allows(BORROW)
    internal val canWarmForSwipe get() = !provisioning && allows(SWIPE)
    internal val canPrepareSwipe get() = !provisioning && allows(BORROW or SWIPE)
    internal fun warmMeasured(localUnits: Int) = provision(MOUNT, localUnits)

    internal fun warmForSwipe() = provision(SWIPE)

    // Platform construction, reparenting and QA observers can all call back synchronously.
    // Nested visible checkouts remain valid but cannot start another speculative allocation.
    private inline fun <T> reserving(block: () -> T): T {
        val previous = provisioning
        provisioning = true
        return try { block() } finally { provisioning = previous }
    }

    private fun mayKeepSpare() = activity !is LifecycleOwner || activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    fun warm() = provision(WARM)

    private fun provision(mask: Int, units: Int = -1) {
        val epoch = pressEpoch
        fun admitted() = epoch == pressEpoch && allows(mask, units) && mayKeepSpare()
        if (provisioning || !admitted()) return
        reserving {
            if (mask == SWIPE) {
                ReaderOpenQaTrace.markContext("reader-idle-spare-start")
                if (!admitted()) return
            }
            acceptReturns = true
            ReaderOpenQaTrace.markContext("spare-warm-start")
            if (!admitted()) return
            val candidate = newView(activity)
            if (!admitted()) return candidate.retire()
            spare = candidate
            ReaderOpenQaTrace.markContext("spare-warm-dispatched")
            if (mask == SWIPE) ReaderOpenQaTrace.markContext("reader-idle-spare-dispatched")
        }
    }

    internal fun acquire(context: Context): NativeMessageBodyView {
        acceptReturns = !closed
        takeReadySpare(context)?.let { return it }
        val epoch = pressEpoch
        return reserving {
            ReaderOpenQaTrace.markContext("renderer-new-start")
            newView(context).also {
                loans[it] = epoch
                ReaderOpenQaTrace.markContext("renderer-new-ready")
            }
        }
    }

    /** Exclusive, detached lease for prediction. Detach before release, just like a visible page. */
    internal fun acquireReady(context: Context): NativeMessageBodyView? {
        if (!hasReady) return null
        return takeReadySpare(context)?.apply {
            if (loans[this] != pressEpoch || prediction?.get() != null || activity.isFinishing || activity.isDestroyed) {
                this@ReaderBodyPool.release(this)
                return null
            }
            prediction = WeakReference(this)
            visibility = View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
    }

    /** The selecting page has separately verified message, source and policy before this transfer. */
    internal fun adoptReady(
        context: Context,
        renderer: NativeMessageBodyView,
        finalParent: MessageContainerView? = null,
    ): NativeMessageBodyView? {
        if (prediction?.get() !== renderer || renderer.parent !== finalParent || loans[renderer] != pressEpoch ||
            !allows(ADOPT) || from(context) !== this) return null
        prediction = null
        renderer.retireForSelected()
        renderer.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        (renderer.context as MutableContextWrapper).baseContext = context
        return renderer
    }

    private fun takeReadySpare(context: Context): NativeMessageBodyView? {
        if (closed) return null
        val idle = spare ?: return null
        spare = null
        loans[idle] = pressEpoch
        // Reserve the slot before any trace, parent or wrapper can synchronously call back.
        // A trim in one of those callbacks must not restamp this checkout.
        reserving {
            ReaderOpenQaTrace.markContext("renderer-acquired-spare")
            (idle.parent as? ViewGroup)?.removeView(idle)
            (idle.context as MutableContextWrapper).baseContext = context
        }
        return idle
    }

    private fun newView(context: Context) = NativeMessageBodyView(MutableContextWrapper(context))

    internal fun release(view: NativeMessageBodyView) {
        val epoch = loans.remove(view) ?: return
        if (prediction?.get() === view) prediction = null
        // Clearing children or detaching may synchronously ask for another warmup.
        reserving {
            view.retire()
            (view.parent as? ViewGroup)?.removeView(view)
        }
        // A new foreground checkout can reopen returns after trim, but not for an old view.
        if (provisioning || epoch != pressEpoch || !allows(RETURN) || !mayKeepSpare()) return
        (view.context as MutableContextWrapper).baseContext = activity
        view.id = View.NO_ID
        spare = view
    }

    fun trim() {
        pressEpoch++
        acceptReturns = false
        prediction = null
        val idle = spare
        spare = null
        pressedDocument?.close()
        idle?.retire()
    }

    override fun close() {
        closed = true
        trim()
    }

    internal companion object {
        private const val BORROW = 1
        private const val SWIPE = 2
        private const val WARM = 4
        private const val RETURN = 8
        private const val ADOPT = 16
        private const val MOUNT = 32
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
