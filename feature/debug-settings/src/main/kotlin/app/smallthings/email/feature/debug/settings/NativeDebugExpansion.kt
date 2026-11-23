package app.smallthings.email.feature.debug.settings

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import kotlinx.coroutines.CoroutineScope
import smallthingz.ui.components.NativeExpansionContent
import smallthingz.ui.components.NativeExpansionView
import smallthingz.ui.components.NativeInputGate

/**
 * The native expansion owns only presentation. The screen retains editors and controls
 * across a completed exit, and closes their logical owners when the route is destroyed.
 */
internal class NativeDebugExpansion(
    context: Context,
    initiallyVisible: Boolean,
    parentScope: CoroutineScope,
    private val retainedContent: View,
    private val inputAllowed: () -> Boolean,
) : FrameLayout(context), NativeInputGate, AutoCloseable {
    private var closed = false
    private val contentAccessibility = retainedContent.importantForAccessibility
    var targetVisible: Boolean = initiallyVisible
        private set

    override val acceptsNativeInput: Boolean
        get() = !closed && targetVisible && isAttachedToWindow && isShown && inputAllowed()

    private val expansion = NativeExpansionView(
        context, initiallyVisible, parentScope,
        factory = {
            object : NativeExpansionContent {
                override val view = retainedContent
                // NativeExpansionView detaches this child after exit. Its draft/identity stays here.
                override fun close() = Unit
            }
        },
    )

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(expansion, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        publishAccessibility()
    }

    fun bindVisible(visible: Boolean) {
        if (closed) return
        val revoke = targetVisible && !visible
        targetVisible = visible
        // Revoke semantics and in-flight input before starting the outgoing presentation.
        publishAccessibility()
        if (revoke) cancelInputAndFocus()
        expansion.visible(visible)
    }

    private fun publishAccessibility() {
        retainedContent.importantForAccessibility =
            if (targetVisible && !closed) contentAccessibility else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private fun cancelInputAndFocus() {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try {
            super.dispatchTouchEvent(cancel)
        } finally {
            cancel.recycle()
        }
        retainedContent.findFocus()?.let { focused ->
            val token = focused.windowToken
            focused.clearFocus()
            if (token != null) {
                context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(token, 0)
            }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        acceptsNativeInput && super.dispatchTouchEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        acceptsNativeInput && super.dispatchKeyEvent(event)

    override fun onRequestFocusInDescendants(direction: Int, previouslyFocusedRect: Rect?): Boolean =
        acceptsNativeInput && super.onRequestFocusInDescendants(direction, previouslyFocusedRect)

    override fun close() {
        if (closed) return
        closed = true
        targetVisible = false
        publishAccessibility()
        cancelInputAndFocus()
        expansion.close()
    }
}
