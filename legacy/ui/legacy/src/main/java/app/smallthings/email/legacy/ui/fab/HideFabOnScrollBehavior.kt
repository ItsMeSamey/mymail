package app.smallthings.email.legacy.ui.fab

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.marginBottom
import app.smallthings.email.core.ui.nativeui.NativeNoticeHost
import java.lang.ref.WeakReference
import kotlin.math.max

/** Keeps the compose action clear of native notices and hides it while scrolling down. */
class HideFabOnScrollBehavior(context: Context, attributes: AttributeSet) :
    CoordinatorLayout.Behavior<NativeComposeButton>(context, attributes) {
    private var hidden = false
    private var additionalHiddenOffset = 0
    private var childReference: WeakReference<NativeComposeButton>? = null

    override fun onAttachedToLayoutParams(lp: CoordinatorLayout.LayoutParams) {
        if (lp.dodgeInsetEdges == Gravity.NO_GRAVITY) lp.dodgeInsetEdges = Gravity.BOTTOM
        super.onAttachedToLayoutParams(lp)
    }

    override fun onDetachedFromLayoutParams() {
        childReference?.get()?.cancelInput()
        childReference = null
        super.onDetachedFromLayoutParams()
    }

    override fun onLayoutChild(parent: CoordinatorLayout, child: NativeComposeButton, layoutDirection: Int): Boolean {
        parent.onLayoutChild(child, layoutDirection)
        childReference = WeakReference(child)
        additionalHiddenOffset = parent.getDependencies(child)
            .filterIsInstance<NativeNoticeHost>()
            .filter { it.isShown }
            .maxOfOrNull { it.height + it.marginBottom } ?: 0
        child.moveToOffset(targetOffset(child), animate = false)
        return true
    }

    override fun onStartNestedScroll(
        parent: CoordinatorLayout,
        child: NativeComposeButton,
        directTargetChild: View,
        target: View,
        axes: Int,
        type: Int,
    ): Boolean = axes and ViewCompat.SCROLL_AXIS_VERTICAL != 0

    override fun onNestedScroll(
        parent: CoordinatorLayout,
        child: NativeComposeButton,
        target: View,
        dxConsumed: Int,
        dyConsumed: Int,
        dxUnconsumed: Int,
        dyUnconsumed: Int,
        type: Int,
        consumed: IntArray,
    ) {
        if (dyConsumed > 0) setHidden(child, true)
        else if (dyConsumed < 0) setHidden(child, false)
    }

    override fun layoutDependsOn(parent: CoordinatorLayout, child: NativeComposeButton, dependency: View): Boolean =
        dependency is NativeNoticeHost

    override fun onDependentViewChanged(
        parent: CoordinatorLayout,
        child: NativeComposeButton,
        dependency: View,
    ): Boolean {
        if (dependency is NativeNoticeHost) {
            additionalHiddenOffset = if (dependency.isShown) dependency.height + dependency.marginBottom else 0
            if (hidden) {
                child.moveToOffset(targetOffset(child), animate = false)
            }
        }
        return false
    }

    override fun onDependentViewRemoved(parent: CoordinatorLayout, child: NativeComposeButton, dependency: View) {
        if (dependency is NativeNoticeHost) {
            additionalHiddenOffset = 0
            if (hidden) {
                child.moveToOffset(targetOffset(child), animate = false)
            }
        }
        super.onDependentViewRemoved(parent, child, dependency)
    }

    private fun targetOffset(child: NativeComposeButton): Float =
        if (hidden) (child.height + child.marginBottom + additionalHiddenOffset).toFloat() + max(0f, child.elevation)
        else 0f

    private fun setHidden(child: NativeComposeButton, next: Boolean) {
        if (hidden == next) return
        hidden = next
        child.moveToOffset(targetOffset(child), animate = true)
    }
}
