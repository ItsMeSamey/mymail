package app.smallthings.email.feature.navigation.drawer.dropdown.ui

import android.content.Context
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.recyclerview.widget.RecyclerView

/** A recycled row retains its natural geometry; only its allocated reveal height changes. */
internal class NativeDrawerFolderRow(context: Context) : FrameLayout(context) {
    val content = LinearLayout(context)
    private var allocatedHeight = 0
    private var naturalHeight = 0
    private var logical = false
    private var capturedTouch: MotionEvent? = null
    var onUserInteraction: (() -> Unit)? = null
    var admitsActions = false
        private set

    init {
        clipChildren = true
        clipToPadding = true
        addView(content)
    }

    fun geometry(height: Int, natural: Int, live: Boolean) {
        if (allocatedHeight == height && naturalHeight == natural && logical == live) return
        allocatedHeight = height
        naturalHeight = natural
        logical = live
        content.visibility = if (natural > 0) VISIBLE else GONE
        val current = layoutParams
        if (current == null) layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, height)
        else if (current.height != height) {
            current.height = height
            layoutParams = current
        }
        updateAdmission()
        requestLayout()
    }

    private fun updateAdmission() {
        val allowed = logical && naturalHeight > 0 && allocatedHeight > 0 && height > 0
        val wasAllowed = admitsActions
        admitsActions = allowed
        capturedTouch?.let { if (!pointersInside(it)) cancelCapturedTouch() }
        if (wasAllowed && !allowed) {
            clearFocus()
            cancelPendingInputEvents()
        }
        importantForAccessibility = if (allowed) IMPORTANT_FOR_ACCESSIBILITY_AUTO
            else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        descendantFocusability = if (allowed) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
    }

    /** Actual revealed intersection, including scroll clipping and pending height shrink. */
    fun actionClip(action: View): Rect? {
        if (!admitsActions || !action.isShown) return null
        var ancestor: View? = action
        while (ancestor != null && ancestor !== this) ancestor = ancestor.parent as? View
        if (ancestor !== this) return null
        val visible = visibleClip() ?: return null
        val bounds = Rect(0, 0, action.width, action.height)
        offsetDescendantRectToMyCoords(action, bounds)
        return if (bounds.intersect(visible) && !bounds.isEmpty) bounds else null
    }

    private fun visibleClip(): Rect? {
        if (!admitsActions) return null
        val visible = Rect()
        return if (getLocalVisibleRect(visible) &&
            visible.intersect(0, 0, width, minOf(height, allocatedHeight))) visible else null
    }

    private fun pointersInside(event: MotionEvent): Boolean {
        val clip = visibleClip() ?: return false
        return (0 until event.pointerCount).all { index ->
            val x = event.getX(index)
            val y = event.getY(index)
            x >= clip.left && x < clip.right && y >= clip.top && y < clip.bottom
        }
    }

    private fun clearCapturedTouch() {
        val old = capturedTouch
        capturedTouch = null
        old?.recycle()
    }

    private fun rememberTouch(event: MotionEvent) {
        clearCapturedTouch()
        capturedTouch = MotionEvent.obtain(event)
    }

    private fun cancelCapturedTouch(fallback: MotionEvent? = null) {
        val source = capturedTouch ?: fallback ?: return
        val cancel = MotionEvent.obtain(source).apply { action = MotionEvent.ACTION_CANCEL }
        clearCapturedTouch()
        try { super.dispatchTouchEvent(cancel) } finally { cancel.recycle() }
    }

    override fun onRequestSendAccessibilityEvent(child: View, event: AccessibilityEvent): Boolean =
        actionClip(child) != null && super.onRequestSendAccessibilityEvent(child, event)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        if (naturalHeight > 0) content.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(naturalHeight, MeasureSpec.EXACTLY),
        )
        setMeasuredDimension(resolveSize(width, widthMeasureSpec), resolveSize(allocatedHeight, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        content.layout(0, 0, width, naturalHeight)
        updateAdmission()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            clearCapturedTouch()
            return super.dispatchTouchEvent(event)
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancelCapturedTouch()
            if (!pointersInside(event)) return false
            onUserInteraction?.invoke()
        } else {
            if (capturedTouch == null) return false
            if (!pointersInside(event)) {
                cancelCapturedTouch()
                return true
            }
        }
        rememberTouch(event)
        try {
            val handled = super.dispatchTouchEvent(event)
            // A child can synchronously trigger a layout/state change while dispatching DOWN.
            if (!handled || !pointersInside(event)) cancelCapturedTouch(event)
            return handled
        } finally {
            if (event.actionMasked == MotionEvent.ACTION_UP) clearCapturedTouch()
        }
    }

    override fun onDetachedFromWindow() {
        cancelCapturedTouch()
        super.onDetachedFromWindow()
    }
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        if (!admitsActions) false else super.dispatchGenericMotionEvent(event)
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        if (!admitsActions) false else super.dispatchKeyEvent(event)
}
