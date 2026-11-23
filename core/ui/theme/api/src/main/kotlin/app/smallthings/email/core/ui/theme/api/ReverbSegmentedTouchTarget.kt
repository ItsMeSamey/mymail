package app.smallthings.email.core.ui.theme.api

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.ceil
import smallthingz.ui.components.NativeInputGate
import smallthingz.ui.components.NativeSegmentedChoice
import smallthingz.ui.components.NativeSegmentedControl
import smallthingz.ui.components.NativeThemeSelector

/**
 * Admits the native segmented control's 48dp target without changing its compact paint.
 * Keep this host and its content across value/palette binds. [close] retires both; a
 * temporary detach only cancels input. The owner supplies authoritative input admission.
 */
class ReverbSegmentedTouchTarget(
    context: Context,
    private val content: View,
    inputAllowed: () -> Boolean = { true },
) : FrameLayout(context), NativeInputGate, AutoCloseable {
    private var inputAllowed: (() -> Boolean)? = inputAllowed
    private var closed = false
    private var forwardedTouchTarget: NativeSegmentedChoice? = null

    override val acceptsNativeInput: Boolean
        get() = !closed && isEnabled && isAttachedToWindow && isShown && hasWindowFocus() &&
            inputAllowed?.invoke() == true

    init {
        require(content is NativeSegmentedControl || content is NativeThemeSelector)
        require(content.parent == null) { "Segmented content already has an owner" }
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        filterTouchesWhenObscured = true
        minimumHeight = minimumTargetHeight()
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL))
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!onFilterTouchEventForSecurity(event) || !acceptsNativeInput) {
            cancelAllGestures(event)
            return false
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancelForwardedGesture(event)
            val choices = content.findChoiceHost()
            if (choices != null && acceptsForwardedTouch(choices)) {
                val bounds = choiceBounds(choices)
                val extra = ((48f * resources.displayMetrics.density - bounds.height()) / 2f).coerceAtLeast(0f)
                // NativeSegmentedChoice projects only external DOWN into the visual child.
                // Subsequent motion keeps its real geometry for native cancellation.
                if (event.x >= bounds.left && event.x < bounds.right &&
                    event.y >= bounds.top - extra && event.y < bounds.bottom + extra &&
                    (event.y < bounds.top || event.y >= bounds.bottom)
                ) {
                    if (dispatchToChoices(choices, event)) {
                        forwardedTouchTarget = choices
                        return true
                    }
                }
            }
        } else {
            forwardedTouchTarget?.let { choices ->
                if (!acceptsForwardedTouch(choices)) {
                    cancelForwardedGesture(event)
                    return false
                }
                val handled = dispatchToChoices(choices, event)
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    forwardedTouchTarget = null
                }
                return handled
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private fun View.findChoiceHost(): NativeSegmentedChoice? {
        if (this is NativeSegmentedChoice) return this
        if (this is ViewGroup) {
            for (index in 0 until childCount) {
                getChildAt(index).findChoiceHost()?.let { return it }
            }
        }
        return null
    }

    private fun acceptsForwardedTouch(choices: NativeSegmentedChoice): Boolean {
        if (!choices.isAttachedToWindow || !choices.isShown || !choices.isEnabled ||
            (content as NativeInputGate).acceptsNativeInput.not()
        ) {
            return false
        }
        var ancestor = choices.parent
        while (ancestor != null && ancestor !== this) ancestor = ancestor.parent
        return ancestor === this
    }

    private fun choiceBounds(choices: NativeSegmentedChoice) = Rect(0, 0, choices.width, choices.height).also {
        offsetDescendantRectToMyCoords(choices, it)
    }

    private fun dispatchToChoices(choices: NativeSegmentedChoice, event: MotionEvent): Boolean {
        val bounds = choiceBounds(choices)
        val local = MotionEvent.obtain(event)
        local.offsetLocation(-bounds.left.toFloat(), -bounds.top.toFloat())
        return try {
            choices.dispatchTouchEvent(local)
        } finally {
            local.recycle()
        }
    }

    private fun cancelForwardedGesture(event: MotionEvent? = null) {
        val choices = forwardedTouchTarget ?: return
        forwardedTouchTarget = null
        val now = SystemClock.uptimeMillis()
        val cancel = event?.let { MotionEvent.obtain(it) }
            ?: MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        cancel.action = MotionEvent.ACTION_CANCEL
        try {
            choices.dispatchTouchEvent(cancel)
        } finally {
            cancel.recycle()
        }
    }

    private fun cancelAllGestures(event: MotionEvent? = null) {
        cancelForwardedGesture(event)
        val now = SystemClock.uptimeMillis()
        val cancel = event?.let { MotionEvent.obtain(it) }
            ?: MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        cancel.action = MotionEvent.ACTION_CANCEL
        try {
            super.dispatchTouchEvent(cancel)
        } finally {
            cancel.recycle()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        minimumHeight = minimumTargetHeight()
    }

    /** Cancels a suspended owner's input without closing controls or changing selection/focus. */
    fun cancelInput() {
        cancelAllGestures()
        content.cancelPendingInputEvents()
        // Native choices are Android CheckBoxes. Pending-event cancellation removes posted
        // callbacks, while clearing pressed also prevents a later unmatched confirm-key UP.
        content.findChoiceHost()?.let { choices ->
            for (index in 0 until choices.childCount) choices.getChildAt(index).isPressed = false
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) cancelInput()
    }

    override fun onDetachedFromWindow() {
        cancelInput()
        super.onDetachedFromWindow()
    }

    override fun close() {
        if (closed) return
        cancelInput()
        closed = true
        inputAllowed = null
        (content as AutoCloseable).close()
        removeAllViews()
    }

    private fun minimumTargetHeight(): Int = ceil(48f * resources.displayMetrics.density).toInt()
}
