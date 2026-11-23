package app.smallthings.email.compat.feature.account.setup.ui.autodiscovery

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import smallthingz.ui.components.NativeExpansionContent
import smallthingz.ui.components.NativeExpansionView
import smallthingz.ui.components.NativeInputGate
import smallthingz.ui.components.NativeMaterialButtonView
import smallthingz.ui.components.NativeModalWindowRuntime

/**
 * Admission/lifetime adapter for the pinned library's source AnimatedVisibility component.
 * NativeExpansionView owns size/fade math, interruptions, one frame clock and duration scaling.
 * Action callbacks must also check [acceptsNativeInput]: not every native button consults ancestor gates.
 */
internal class NativeDiscoveryReveal(
    context: Context,
    private val owner: LifecycleOwner,
    initiallyVisible: Boolean,
    private val retainedView: View,
    bottomInsetPx: Int = 0,
) : FrameLayout(context), NativeInputGate, AutoCloseable {
    private var requestedVisible = initiallyVisible
    private var attached = false
    private var closed = false
    private var admitted = false
    private val runtime = NativeModalWindowRuntime(context)

    // Keep a gate with the retained subtree for gate-aware native controls even after
    // presentation exit. Buttons additionally guard their actual action callbacks.
    private val retained = object : FrameLayout(context), NativeInputGate {
        override val acceptsNativeInput get() = this@NativeDiscoveryReveal.acceptsNativeInput
    }.apply {
        setPadding(0, 0, 0, bottomInsetPx)
        addView(retainedView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }
    private val expansion = NativeExpansionView(context, initiallyVisible, runtime.scope) {
        object : NativeExpansionContent {
            override val view: View = retained
            // Keep controls and their state for a reversal or later re-expansion.
            // The logical route owner closes them, not the presentation exit.
            override fun close() = Unit
        }
    }
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY) close() else bindAdmission()
    }

    override val acceptsNativeInput: Boolean
        get() = !closed && requestedVisible && attached && isShown &&
            owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    init {
        clipChildren = true
        clipToPadding = true
        addView(expansion, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        bindAdmission()
        owner.lifecycle.addObserver(lifecycleObserver)
    }

    fun visible(value: Boolean) {
        if (closed) return
        requestedVisible = value
        // Revoke authority before the outgoing pixels begin their exit.
        bindAdmission()
        expansion.visible(value)
    }

    private fun bindAdmission() {
        val next = acceptsNativeInput
        if (admitted && !next) {
            retained.cancelPendingInputEvents()
            cancelNativeInput(retainedView)
            retained.clearFocus()
        }
        admitted = next
        importantForAccessibility = if (next) IMPORTANT_FOR_ACCESSIBILITY_NO
            else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        retained.importantForAccessibility = importantForAccessibility
        retained.descendantFocusability = if (next) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
        runtime.setStarted(!closed && attached && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }

    private fun cancelNativeInput(view: View) {
        (view as? NativeMaterialButtonView)?.cancelInput()
        if (view is ViewGroup) for (index in 0 until view.childCount) cancelNativeInput(view.getChildAt(index))
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        acceptsNativeInput && super.dispatchTouchEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        acceptsNativeInput && super.dispatchKeyEvent(event)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        bindAdmission()
    }

    override fun onDetachedFromWindow() {
        attached = false
        bindAdmission()
        super.onDetachedFromWindow()
    }

    override fun close() {
        if (closed) return
        closed = true
        bindAdmission()
        owner.lifecycle.removeObserver(lifecycleObserver)
        expansion.close()
        runtime.close()
        closeControls(retainedView)
    }

    private fun closeControls(view: View) {
        if (view is ViewGroup) for (index in 0 until view.childCount) closeControls(view.getChildAt(index))
        (view as? AutoCloseable)?.close()
    }
}
